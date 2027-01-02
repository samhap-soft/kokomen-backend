package com.samhap.kokomen.global.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.samhap.kokomen.global.config.PoolResettingFlywayMigrationStrategy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

// 운영과 같은 자동 설정(DataSource → Flyway)으로 마이그레이션한 뒤 앱이 받는 연결의 세션 값을 본다.
//
// 마이그레이션은 db/pool-reset-probe의 V1 하나다. 운영 V53·V54처럼 Flyway 연결에 SET SESSION(READ COMMITTED, 잠금 대기 7초·13초)을
// 걸고 그 연결의 id를 남긴다. db/migration에 두면 앱 컨텍스트와 다른 스크래치 테스트가 그 파일까지 적용하므로 따로 둔다.
//
// 앱 컨텍스트(BaseTest)는 쓰지 않는다. 그 컨텍스트는 이미 마이그레이션한 DB에서 뜨면 적용할 마이그레이션이 없어 누수가 생기지 않는다.
// SystemDesignSeedScriptTest처럼 스크래치 스키마를 테스트마다 새로 만든다. ApplicationContextRunner는 application.yml을 읽지 않는다.
// 운영 Flyway 설정 중 기본값과 다른 것은 baseline-on-migrate뿐이고, 빈 스키마에서는 하는 일이 없어 그대로 둔다.
//
// 풀 크기(최소 유휴 연결 수도 같다)만큼 연결을 한꺼번에 쥐고 모두 본다. 풀이 쥘 수 있는 연결이 그것뿐이라, 풀에 남은 연결(Flyway가 쓴
// 연결 포함)이 반드시 그중에 있다.
class PoolResettingFlywayMigrationStrategyTest {

    private static final String SCRATCH_SCHEMA = "kokomen_test_pool_reset_scratch";
    private static final String ADMIN_JDBC_URL = "jdbc:mysql://localhost:13306/?serverTimezone=Asia/Seoul";
    private static final String SCRATCH_JDBC_URL =
            "jdbc:mysql://localhost:13306/" + SCRATCH_SCHEMA + "?serverTimezone=Asia/Seoul&characterEncoding=UTF-8";
    private static final int POOL_SIZE = 3;
    private static final String SESSION_VALUES_SQL = """
            SELECT CONNECTION_ID(),
                   @@session.transaction_isolation, @@global.transaction_isolation,
                   @@session.innodb_lock_wait_timeout, @@global.innodb_lock_wait_timeout,
                   @@session.lock_wait_timeout, @@global.lock_wait_timeout
            """;

    private static final ApplicationContextRunner WITHOUT_POOL_RESET = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
            .withPropertyValues(
                    "spring.datasource.url=" + SCRATCH_JDBC_URL,
                    "spring.datasource.username=root",
                    "spring.datasource.password=root",
                    "spring.datasource.hikari.maximum-pool-size=" + POOL_SIZE,
                    "spring.flyway.locations=classpath:db/pool-reset-probe");
    private static final ApplicationContextRunner WITH_POOL_RESET =
            WITHOUT_POOL_RESET.withUserConfiguration(PoolResettingFlywayMigrationStrategy.class);

    @BeforeEach
    void recreateScratchSchema() throws SQLException {
        executeAsAdmin("DROP DATABASE IF EXISTS " + SCRATCH_SCHEMA);
        executeAsAdmin("CREATE DATABASE " + SCRATCH_SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
    }

    @AfterEach
    void dropScratchSchema() throws SQLException {
        executeAsAdmin("DROP DATABASE IF EXISTS " + SCRATCH_SCHEMA);
    }

    // 대조군이다. 풀을 비우지 않으면 Flyway가 쓴 연결이 세션 값을 지닌 채 풀에 남는 것을 이 준비로 볼 수 있어야, 아래 테스트가 빈
    // 검사로 통과하지 않는다. HikariCP나 드라이버가 세션 값을 되돌리게 되면 이 테스트가 먼저 실패한다.
    @Test
    void 풀을_비우지_않으면_마이그레이션이_건_세션_값이_앱_연결에_남는다() {
        WITHOUT_POOL_RESET.run(context -> {
            assertThat(context).hasNotFailed();
            long migrationConnectionId = readMigrationConnectionId();

            List<SessionValues> sessions = readEveryPooledSession(context.getBean(DataSource.class));

            assertThat(sessions).anySatisfy(session -> assertThat(session)
                    .extracting(SessionValues::connectionId, SessionValues::isolation,
                            SessionValues::innodbLockWaitTimeout, SessionValues::lockWaitTimeout)
                    .containsExactly(migrationConnectionId, "READ-COMMITTED", 7L, 13L));
        });
    }

    @Test
    void 마이그레이션이_건_세션_값은_마이그레이션_뒤의_앱_연결에_남지_않는다() {
        WITH_POOL_RESET.run(context -> {
            assertThat(context).hasNotFailed();
            DataSource dataSource = context.getBean(DataSource.class);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(dataSource);
            long migrationConnectionId = readMigrationConnectionId();

            List<SessionValues> sessions = readEveryPooledSession(dataSource);

            assertThat(sessions).hasSize(POOL_SIZE)
                    .noneMatch(session -> session.connectionId() == migrationConnectionId)
                    .allSatisfy(SessionValues::assertServerDefaults);
        });
    }

    // 적용할 마이그레이션이 없어도 Flyway는 연결을 빌려 기록을 확인하고, spring.flyway.init-sqls와 콜백은 그 연결에서 돈다. 마이그레이션을
    // 적용했을 때만 비우면 그 세션 값이 남는다. 세션 값을 먼저 읽는다. Flyway는 연결을 열 때마다 init-sqls를 돌리므로, 기동 뒤의
    // info()가 빌린 연결에도 그 값이 남는다(이 빈은 기동 때의 마이그레이션만 맡는다).
    @Test
    void 적용할_마이그레이션이_없어도_Flyway가_쓴_연결은_앱에_넘기지_않는다() {
        WITH_POOL_RESET.run(context -> assertThat(context).hasNotFailed());

        WITH_POOL_RESET.withPropertyValues("spring.flyway.init-sqls=SET SESSION innodb_lock_wait_timeout = 7")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    List<SessionValues> sessions = readEveryPooledSession(context.getBean(DataSource.class));

                    assertThat(sessions).hasSize(POOL_SIZE).allSatisfy(SessionValues::assertServerDefaults);
                    assertThat(context.getBean(Flyway.class).info().pending()).isEmpty();
                });
    }

    // spring.flyway.user를 주면 Boot는 Flyway에 풀이 없는 DataSource(SimpleDriverDataSource)를 준다. 내보낼 풀이 없어도 기동을 막지 않고,
    // 앱 풀은 Flyway가 빌리지 않았으므로 기본값이다.
    @Test
    void Flyway가_풀이_없는_DataSource를_쓰면_그대로_기동하고_앱_연결은_기본값이다() {
        WITH_POOL_RESET.withPropertyValues("spring.flyway.user=root").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource())
                    .isNotSameAs(context.getBean(DataSource.class));
            assertThat(context.getBean(Flyway.class).info().applied()).hasSize(1);

            List<SessionValues> sessions = readEveryPooledSession(context.getBean(DataSource.class));

            assertThat(sessions).hasSize(POOL_SIZE).allSatisfy(SessionValues::assertServerDefaults);
        });
    }

    // 하나씩 빌리고 돌려주면 같은 연결만 다시 받을 수 있어, 풀 크기만큼 한꺼번에 쥔다.
    private static List<SessionValues> readEveryPooledSession(DataSource dataSource) throws SQLException {
        List<Connection> borrowed = new ArrayList<>();
        try {
            List<SessionValues> sessions = new ArrayList<>();
            for (int count = 0; count < POOL_SIZE; count++) {
                Connection connection = dataSource.getConnection();
                borrowed.add(connection);
                sessions.add(readSession(connection));
            }
            return sessions;
        } finally {
            for (Connection connection : borrowed) {
                connection.close();
            }
        }
    }

    private static SessionValues readSession(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(SESSION_VALUES_SQL)) {
            resultSet.next();
            return new SessionValues(resultSet.getLong(1), resultSet.getString(2), resultSet.getString(3),
                    resultSet.getLong(4), resultSet.getLong(5), resultSet.getLong(6), resultSet.getLong(7));
        }
    }

    // 앱 풀을 거치지 않고 읽는다. 앱 풀에서 빌리면 그 연결이 쥘 연결 수를 하나 차지한다.
    private static long readMigrationConnectionId() throws SQLException {
        try (Connection connection = DriverManager.getConnection(SCRATCH_JDBC_URL, "root", "root");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT connection_id FROM pool_reset_probe")) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private static void executeAsAdmin(String sql) throws SQLException {
        try (Connection adminConnection = DriverManager.getConnection(ADMIN_JDBC_URL, "root", "root");
             Statement statement = adminConnection.createStatement()) {
            statement.execute(sql);
        }
    }

    private record SessionValues(
            long connectionId,
            String isolation,
            String globalIsolation,
            long innodbLockWaitTimeout,
            long globalInnodbLockWaitTimeout,
            long lockWaitTimeout,
            long globalLockWaitTimeout
    ) {

        void assertServerDefaults() {
            assertThat(this).as("연결 %d의 세션 값", connectionId)
                    .extracting(SessionValues::isolation, SessionValues::innodbLockWaitTimeout,
                            SessionValues::lockWaitTimeout)
                    .containsExactly(globalIsolation, globalInnodbLockWaitTimeout, globalLockWaitTimeout);
        }
    }
}
