package com.samhap.kokomen.global.migration;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.global.config.PoolResettingFlywayMigrationStrategy;
import com.zaxxer.hikari.HikariConfigMXBean;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceUnwrapper;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

// 운영과 같은 자동 설정(DataSource → Flyway)으로 마이그레이션한 뒤 앱이 받는 연결의 세션 값을 본다.
//
// 마이그레이션은 db/pool-reset-probe의 V1 하나다. 운영 V53·V54처럼 Flyway 연결에 SET SESSION(READ COMMITTED, 잠금 대기 7초·13초)을
// 걸고 그 연결의 id를 남긴다. db/migration에 두면 앱 컨텍스트와 다른 스크래치 테스트가 그 파일까지 적용하므로 따로 둔다.
//
// 앱 컨텍스트(BaseTest)는 쓰지 않는다. 그 컨텍스트는 이미 마이그레이션한 DB에서 뜨면 적용할 마이그레이션이 없어 누수가 생기지 않는다.
// SystemDesignSeedScriptTest처럼 스크래치 스키마를 쓰고, 여기서는 테스트마다 새로 만든다. ApplicationContextRunner는 application.yml을 읽지
// 않는다. 운영 Flyway 설정 중 기본값과 다른 것은 baseline-on-migrate뿐이고, 빈 스키마에서는 하는 일이 없어 그대로 둔다. 테스트 JVM의
// 시스템 속성과 환경 변수도 읽지 않게 지운다(probeRunner).
//
// 풀 크기만큼 연결을 한꺼번에 쥐고 모두 본다. 풀이 쥘 수 있는 연결이 그것뿐이라, 풀에 남은 연결(Flyway가 쓴 연결 포함)이 반드시 그중에
// 있다. 그래서 풀 크기가 실제로 그 값인지 먼저 본다.
class PoolResettingFlywayMigrationStrategyTest {

    private static final String SCRATCH_SCHEMA = "kokomen_test_pool_reset_scratch";
    // 바깥 설정이 Flyway를 보내려는 스키마다. 대조군은 매번 만들고, 격리 테스트는 격리가 깨질 때만 만든다. 스크래치 스키마와 함께 지운다.
    private static final String OUTSIDE_SCHEMA = "kokomen_test_pool_reset_outside";
    private static final String ADMIN_JDBC_URL = "jdbc:mysql://localhost:13306/?serverTimezone=Asia/Seoul";
    private static final String SCRATCH_JDBC_URL =
            "jdbc:mysql://localhost:13306/" + SCRATCH_SCHEMA + "?serverTimezone=Asia/Seoul&characterEncoding=UTF-8";
    private static final int POOL_SIZE = 3;
    private static final String INIT_SQLS_SETTING = "spring.flyway.init-sqls=SET SESSION innodb_lock_wait_timeout = 7";
    private static final String SESSION_VALUES_SQL = """
            SELECT CONNECTION_ID(),
                   @@session.transaction_isolation, @@global.transaction_isolation,
                   @@session.innodb_lock_wait_timeout, @@global.innodb_lock_wait_timeout,
                   @@session.lock_wait_timeout, @@global.lock_wait_timeout
            """;

    private static final ApplicationContextRunner WITHOUT_POOL_RESET =
            probeRunner(AnnotationConfigApplicationContext::new);
    private static final ApplicationContextRunner WITH_POOL_RESET =
            WITHOUT_POOL_RESET.withUserConfiguration(PoolResettingFlywayMigrationStrategy.class);

    private Logger strategyLogger;
    private ListAppender<ILoggingEvent> strategyLogs;

    // 로그 수집을 SQL보다 먼저 붙인다. setUp이 실패해도 JUnit은 tearDown을 부르는데, 그때 뗄 로거가 없으면 NPE가 원래 실패에 덧붙고
    // 스키마 정리를 건너뛴다.
    @BeforeEach
    void setUp() throws SQLException {
        strategyLogger = (Logger) LoggerFactory.getLogger(PoolResettingFlywayMigrationStrategy.class);
        strategyLogs = new ListAppender<>();
        strategyLogs.start();
        strategyLogger.addAppender(strategyLogs);
        dropSchemas();
        executeAsAdmin("CREATE DATABASE " + SCRATCH_SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
    }

    @AfterEach
    void tearDown() throws SQLException {
        strategyLogger.detachAppender(strategyLogs);
        dropSchemas();
    }

    // 대조군이다. 풀을 비우지 않으면 마이그레이션을 적용한 Flyway 연결이 세션 값을 지닌 채 풀에 남는 것을 이 준비로 볼 수 있어야,
    // 마이그레이션 뒤를 보는 테스트가 빈 검사로 통과하지 않는다. HikariCP나 드라이버가 세션 값을 되돌리게 되면 이 테스트가 먼저 실패한다.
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

            assertThat(sessions).noneMatch(session -> session.connectionId() == migrationConnectionId)
                    .allSatisfy(SessionValues::assertServerDefaults);
        });
    }

    // 대조군이다. 적용할 마이그레이션이 없어도 Flyway는 연결을 빌려 기록을 확인하고, spring.flyway.init-sqls는 Flyway가 연 연결마다
    // 돈다. 풀을 비우지 않으면 그 값이 남는 것을 볼 수 있어야 아래 테스트가 빈 검사로 통과하지 않는다.
    @Test
    void 풀을_비우지_않으면_적용할_마이그레이션이_없어도_init_sqls_값이_앱_연결에_남는다() {
        long firstMigrationConnectionId = migrateOnce(WITHOUT_POOL_RESET);

        WITHOUT_POOL_RESET.withPropertyValues(INIT_SQLS_SETTING).run(context -> {
            assertThat(context).hasNotFailed();

            List<SessionValues> sessions = readEveryPooledSession(context.getBean(DataSource.class));

            assertThat(sessions).anySatisfy(session -> assertThat(session.innodbLockWaitTimeout()).isEqualTo(7L));
            assertThat(readMigrationConnectionId()).isEqualTo(firstMigrationConnectionId);
        });
    }

    // 마이그레이션을 적용했을 때만 비우면 위 대조군의 값이 남는다. 세션 값을 먼저 읽는다. Flyway는 연결을 열 때마다 init-sqls를 돌리므로,
    // 기동 뒤에 Flyway를 다시 부르면 그 연결에도 값이 남는다(이 빈은 기동 때의 마이그레이션만 맡는다). 두 번째 기동이 아무것도 적용하지
    // 않았는지는 V1이 남긴 연결 id가 그대로인지로 본다.
    @Test
    void 적용할_마이그레이션이_없어도_Flyway가_쓴_연결은_앱에_넘기지_않는다() {
        long firstMigrationConnectionId = migrateOnce(WITH_POOL_RESET);

        WITH_POOL_RESET.withPropertyValues(INIT_SQLS_SETTING).run(context -> {
            assertThat(context).hasNotFailed();

            List<SessionValues> sessions = readEveryPooledSession(context.getBean(DataSource.class));

            assertThat(sessions).allSatisfy(SessionValues::assertServerDefaults);
            assertThat(readMigrationConnectionId()).isEqualTo(firstMigrationConnectionId);
        });
    }

    // 쿼리 로깅 프록시처럼 앱 DataSource를 감싸도 Flyway는 감싼 DataSource를 받는다. 이 빈은 그 안의 HikariCP 풀을 찾아 비운다.
    @Test
    void 앱_DataSource를_감싸도_안의_HikariCP_풀을_비운다() {
        WITH_POOL_RESET.withUserConfiguration(WrappingDataSourceConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            DataSource dataSource = context.getBean(DataSource.class);
            assertThat(dataSource).isInstanceOf(DelegatingDataSource.class);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(dataSource);
            long migrationConnectionId = readMigrationConnectionId();

            List<SessionValues> sessions = readEveryPooledSession(dataSource);

            assertThat(sessions).noneMatch(session -> session.connectionId() == migrationConnectionId)
                    .allSatisfy(SessionValues::assertServerDefaults);
        });
    }

    // spring.flyway.user를 주면 Boot는 Flyway에 SimpleDriverDataSource를 준다. 연결을 늘 새로 열어 남는 세션이 없으니 비울 풀도 경고도 없다.
    @Test
    void Flyway가_SimpleDriverDataSource를_쓰면_경고_없이_그대로_기동한다() {
        WITH_POOL_RESET.withPropertyValues("spring.flyway.user=root").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource())
                    .isInstanceOf(SimpleDriverDataSource.class);
            assertThat(context.getBean(Flyway.class).info().applied()).hasSize(1);
            assertThat(strategyLogs.list).noneMatch(event -> event.getLevel() == Level.WARN);
        });
    }

    // 풀을 찾지 못하는 DataSource면 비우지 못한다. 운영 기동은 막지 않고 WARN만 남긴다.
    @Test
    void Flyway_DataSource에서_HikariCP_풀을_찾지_못하면_WARN만_남기고_기동한다() {
        WITH_POOL_RESET.withUserConfiguration(PoolHidingDataSourceConfiguration.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource())
                    .isInstanceOf(PoolHidingDataSource.class);
            assertThat(context.getBean(Flyway.class).info().applied()).hasSize(1);
            assertThat(strategyLogs.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).contains(PoolHidingDataSource.class.getName());
            });
        });
    }

    // 대조군이다. spring.flyway.schemas가 컨텍스트에 닿으면 Flyway는 그 스키마를 만들고 probe 마이그레이션을 거기 적용한다. 바깥
    // 스키마가 생기는 것을 이 준비로 볼 수 있어야 아래 두 격리 테스트가 빈 검사로 통과하지 않는다. 값은 격리가 지우지 않는
    // withPropertyValues로 준다.
    @Test
    void Flyway_설정이_컨텍스트에_닿으면_probe_마이그레이션은_바깥_스키마로_간다() {
        WITH_POOL_RESET.withPropertyValues("spring.flyway.schemas=" + OUTSIDE_SCHEMA).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(schemaExists(OUTSIDE_SCHEMA)).isTrue();
        });
    }

    // 테스트 JVM의 시스템 속성에 Flyway 설정이 있어도 probe 마이그레이션은 스크래치 스키마에만 닿는다.
    @Test
    void 시스템_속성의_Flyway_설정은_probe_마이그레이션에_닿지_않는다() {
        WITH_POOL_RESET.withSystemProperties("spring.flyway.schemas=" + OUTSIDE_SCHEMA).run(context -> {
            assertThat(System.getProperty("spring.flyway.schemas")).isEqualTo(OUTSIDE_SCHEMA);
            assertMigratedOnlyScratchSchema(context);
        });
    }

    // 환경 변수도 같다. 테스트 JVM의 환경 변수는 바꿀 수 없어, StandardEnvironment가 시스템 속성과 환경 변수를 읽는 두 메서드를 바꾼
    // 환경으로 띄운다. 시스템 속성은 없고 환경 변수는 SPRING_FLYWAY_SCHEMAS 하나뿐이라, 이 환경을 그대로 쓰는 컨텍스트라면
    // spring.flyway.schemas를 그 값으로 읽는다. 테스트 JVM에 같은 키가 있어도 이 준비는 흔들리지 않는다.
    @Test
    void 환경_변수의_Flyway_설정은_probe_마이그레이션에_닿지_않는다() {
        StandardEnvironment environment = new StandardEnvironment() {
            @Override
            public Map<String, Object> getSystemProperties() {
                return Map.of();
            }

            @Override
            public Map<String, Object> getSystemEnvironment() {
                return Map.of("SPRING_FLYWAY_SCHEMAS", OUTSIDE_SCHEMA);
            }
        };
        assertThat(environment.getProperty("spring.flyway.schemas")).isEqualTo(OUTSIDE_SCHEMA);

        probeRunner(() -> {
            AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
            context.setEnvironment(environment);
            return context;
        }).withUserConfiguration(PoolResettingFlywayMigrationStrategy.class)
                .run(PoolResettingFlywayMigrationStrategyTest::assertMigratedOnlyScratchSchema);
    }

    // ApplicationContextRunner의 환경은 테스트 JVM의 시스템 속성과 환경 변수를 물려받고, withPropertyValues는 준 키만 덮는다. 그러면
    // SPRING_FLYWAY_SCHEMAS나 -Dspring.flyway.url 같은 바깥 설정이 probe 마이그레이션을 스크래치 스키마 밖(다른 스키마, 다른 서버)에
    // 적용하는데, tearDown은 그곳을 지우지 않는다. 그래서 띄우기 전에 두 속성 소스를 지운다.
    private static ApplicationContextRunner probeRunner(Supplier<ConfigurableApplicationContext> contextFactory) {
        return new ApplicationContextRunner(contextFactory)
                .withInitializer(context -> {
                    MutablePropertySources propertySources = context.getEnvironment().getPropertySources();
                    propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                    propertySources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                })
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                        FlywayAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=" + SCRATCH_JDBC_URL,
                        "spring.datasource.username=root",
                        "spring.datasource.password=root",
                        "spring.datasource.hikari.maximum-pool-size=" + POOL_SIZE,
                        "spring.flyway.locations=classpath:db/pool-reset-probe");
    }

    // 빈 스키마에 V1을 적용하고 컨텍스트를 닫는다. V1이 남긴 연결 id를 돌려준다.
    private static long migrateOnce(ApplicationContextRunner runner) {
        runner.run(context -> assertThat(context).hasNotFailed());
        try {
            return readMigrationConnectionId();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // 바깥 스키마는 생기지 않았고, V1은 스크래치 스키마에 적용됐다.
    private static void assertMigratedOnlyScratchSchema(AssertableApplicationContext context) throws SQLException {
        assertThat(context).hasNotFailed();
        assertThat(schemaExists(OUTSIDE_SCHEMA)).as("바깥 스키마 %s가 있는지", OUTSIDE_SCHEMA).isFalse();
        assertThat(readMigrationConnectionId()).isPositive();
    }

    // 하나씩 빌리고 돌려주면 같은 연결만 다시 받을 수 있어, 풀 크기만큼 한꺼번에 쥔다.
    private static List<SessionValues> readEveryPooledSession(DataSource dataSource) throws SQLException {
        HikariDataSource pool = DataSourceUnwrapper.unwrap(dataSource, HikariConfigMXBean.class,
                HikariDataSource.class);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(POOL_SIZE);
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

    // 관찰하는 앱 풀을 건드리지 않고(연결 구성과 빌리는 순서를 바꾸지 않고) 읽는다.
    private static long readMigrationConnectionId() throws SQLException {
        try (Connection connection = DriverManager.getConnection(SCRATCH_JDBC_URL, "root", "root");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT connection_id FROM pool_reset_probe")) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private static boolean schemaExists(String schema) throws SQLException {
        try (Connection adminConnection = DriverManager.getConnection(ADMIN_JDBC_URL, "root", "root");
             PreparedStatement statement = adminConnection.prepareStatement(
                     "SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
            statement.setString(1, schema);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getLong(1) > 0;
            }
        }
    }

    private static void dropSchemas() throws SQLException {
        executeAsAdmin("DROP DATABASE IF EXISTS " + SCRATCH_SCHEMA);
        executeAsAdmin("DROP DATABASE IF EXISTS " + OUTSIDE_SCHEMA);
    }

    private static void executeAsAdmin(String sql) throws SQLException {
        try (Connection adminConnection = DriverManager.getConnection(ADMIN_JDBC_URL, "root", "root");
             Statement statement = adminConnection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class WrappingDataSourceConfiguration {

        @Bean
        static BeanPostProcessor wrappingDataSourcePostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof HikariDataSource hikariDataSource
                            ? new DelegatingDataSource(hikariDataSource) : bean;
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PoolHidingDataSourceConfiguration {

        @Bean
        static BeanPostProcessor poolHidingDataSourcePostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof HikariDataSource hikariDataSource
                            ? new PoolHidingDataSource(hikariDataSource) : bean;
                }
            };
        }
    }

    // 연결만 넘기고 감싼 풀은 드러내지 않는다(unwrap·isWrapperFor는 자기 자신만 안다).
    static class PoolHidingDataSource extends AbstractDataSource {

        private final DataSource target;

        PoolHidingDataSource(DataSource target) {
            this.target = target;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return target.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return target.getConnection(username, password);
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
