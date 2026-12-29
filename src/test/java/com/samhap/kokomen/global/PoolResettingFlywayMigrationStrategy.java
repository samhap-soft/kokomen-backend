package com.samhap.kokomen.global;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

/**
 * 스키마가 비어 있으면(CI나 새로 띄운 컨테이너에서 처음 뜬 컨텍스트) Flyway가 앱 커넥션 풀의 연결을 빌려 모든 마이그레이션을 적용한다. V53은 그
 * 연결에 {@code SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED}와 잠금 대기 한도(innodb_lock_wait_timeout 10초,
 * lock_wait_timeout 15초)를 걸고, V54도 같은 잠금 대기 한도를 건다. 세션 값은 연결을 풀에 돌려줘도 남아, 그 연결을 받은 테스트만 READ
 * COMMITTED로 돈다. 운영은 V53·V54를 적용한 배포가 지났으므로 모든 연결이 기본값(REPEATABLE READ, innodb_lock_wait_timeout 50초,
 * lock_wait_timeout 1년)이다. 마이그레이션을 마친 뒤 풀의 연결을 모두 내보내, 테스트도 기본값으로 새로 연 연결만 쓰게 한다. 이미
 * 마이그레이션한 DB(계속 띄워 둔 로컬 test-mysql 등)에서는 적용할 마이그레이션이 없어 내보내기가 바꾸는 것이 없다.
 */
@Component
public class PoolResettingFlywayMigrationStrategy implements FlywayMigrationStrategy {

    private final DataSource dataSource;

    public PoolResettingFlywayMigrationStrategy(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void migrate(Flyway flyway) {
        flyway.migrate();
        hikariPool().softEvictConnections();
    }

    // 풀을 찾지 못하면 내보내기를 조용히 건너뛰지 않고 컨텍스트 기동을 실패시킨다. 건너뛰면 REPEATABLE READ에 기대는 테스트가 READ COMMITTED
    // 연결로 돌아 회귀를 놓친다.
    private HikariPoolMXBean hikariPool() {
        try {
            HikariPoolMXBean pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
            if (pool == null) {
                throw new IllegalStateException("테스트 커넥션 풀이 아직 열리지 않았습니다.");
            }
            return pool;
        } catch (SQLException e) {
            throw new IllegalStateException("테스트 커넥션 풀을 찾지 못했습니다.", e);
        }
    }
}
