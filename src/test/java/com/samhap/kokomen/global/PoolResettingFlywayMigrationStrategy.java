package com.samhap.kokomen.global;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

/**
 * 테스트 DB는 매번 비어 있어 Flyway가 모든 마이그레이션을 적용한다. Flyway는 앱의 커넥션 풀에서 연결을 빌리는데, V53이 그 연결에
 * {@code SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED}와 잠금 대기 한도(innodb_lock_wait_timeout 10초,
 * lock_wait_timeout 15초)를 건다. 세션 값은 연결을 풀에 돌려줘도 남아, 그 연결을 받은 테스트만 READ COMMITTED로 돈다. 운영은 이미 적용한
 * V53을 다시 돌리지 않아 모든 연결이 기본값(REPEATABLE READ, 50초)이다. 마이그레이션을 마친 뒤 풀의 연결을 모두 내보내, 테스트도 기본값으로
 * 새로 연 연결만 쓰게 한다.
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
        HikariPoolMXBean pool = hikariPool();
        if (pool != null) {
            pool.softEvictConnections();
        }
    }

    private HikariPoolMXBean hikariPool() {
        try {
            if (!dataSource.isWrapperFor(HikariDataSource.class)) {
                return null;
            }
            return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        } catch (SQLException e) {
            throw new IllegalStateException("테스트 커넥션 풀을 찾지 못했습니다.", e);
        }
    }
}
