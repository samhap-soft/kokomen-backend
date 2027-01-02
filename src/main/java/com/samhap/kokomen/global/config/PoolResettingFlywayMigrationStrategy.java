package com.samhap.kokomen.global.config;

import com.zaxxer.hikari.HikariConfigMXBean;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.DataSourceUnwrapper;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.stereotype.Component;

/**
 * Flyway 마이그레이션을 마친 뒤 Flyway가 쓴 커넥션 풀의 연결을 모두 내보낸다(HikariCP softEvictConnections). 그 뒤 앱은 새로 연 연결만
 * 받는다.
 *
 * <p>Spring Boot의 Flyway는 spring.flyway.url·user를 주지 않으면 앱의 커넥션 풀에서 연결을 빌리고, MySQL에서는 적용할 마이그레이션을 모두
 * 한 연결로 적용한다. 마이그레이션 SQL의 {@code SET SESSION}은 그 연결에 남는다. V53·V54의 잠금 대기 한도(10초·15초)는 바로 다음 문장부터
 * 걸리고(같은 트랜잭션 안에서도), V53의 {@code TRANSACTION ISOLATION LEVEL READ COMMITTED}는 그 연결의 다음 트랜잭션부터 걸린다. V53
 * 머리말은 트랜잭션 안이라 격리 수준 문장이 무효라고 적었지만, 그 파일의 DELETE에만 걸리지 않을 뿐이다. Flyway는 마이그레이션마다 사용자
 * 변수(DB 계정이 performance_schema.user_variables_by_thread를 읽을 수 있을 때만)와 foreign_key_checks·sql_safe_updates·현재 스키마만
 * 되돌리고, HikariCP는 JDBC API로 바꾼 값만 되돌린다. 그래서 세션 값이 같은 배포의 뒤 마이그레이션에 이어지고, 연결이 그 값을 지닌 채
 * 풀로 돌아간다. 그 연결을 받은 요청은 연결이 은퇴할 때까지(maxLifetime, 최대 30분) 기본값(REPEATABLE READ, innodb_lock_wait_timeout
 * 50초, lock_wait_timeout 1년)과 다르게 돈다.
 *
 * <p>내보낸 연결은 쉬고 있으면 바로 닫히고, 쓰는 중이면 돌려받을 때 닫힌다. 기동 중이라 풀을 쓰는 것은 Flyway뿐이고(JPA·JdbcTemplate은
 * 마이그레이션 뒤에 만든다), 닫힌 만큼 풀이 새 연결로 다시 채운다. 적용할 마이그레이션이 없어도 내보낸다. spring.flyway.init-sqls와
 * Flyway 콜백은 그때도 Flyway가 빌린 연결에서 돈다.
 *
 * <p>Flyway에 준 DataSource에서 HikariCP 풀을 찾지 못하면 내보내지 못한다. DataSource를 감싼 프록시는 DataSourceUnwrapper가 벗긴다.
 * spring.flyway.url·user를 주면 Boot가 Flyway에 주는 SimpleDriverDataSource는 연결을 늘 새로 열고 닫을 때 세션도 끝나므로 그대로 둔다. 그
 * 밖의 DataSource(연결 하나를 계속 쓰는 SingleConnectionDataSource 포함)면 WARN만 남기고 기동은 막지 않는다.
 *
 * <p>마이그레이션을 쓸 때 주의한다.
 * <ul>
 *     <li>{@code SET SESSION} 값은 같은 배포에서 뒤따르는 마이그레이션에도 이어진다. 그 파일에서만 필요하면 파일 끝에서
 *     {@code SET SESSION <변수> = DEFAULT}로 전역 값으로 되돌린다.</li>
 *     <li>{@code SET GLOBAL}·{@code SET PERSIST}는 새 연결과 다른 인스턴스에도 걸리고 내보내기로 되돌아가지 않는다. 쓰지 않는다.</li>
 *     <li>spring.flyway.init-sqls에 세션 값을 두지 않는다. Flyway는 연결을 열 때마다 그것을 돌리는데, 기동 뒤에 Flyway를 다시 부르는
 *     곳(actuator flyway 엔드포인트 등)은 이 빈을 거치지 않아 그 연결이 풀에 남는다.</li>
 *     <li>이미 적용한 마이그레이션은 주석도 고치지 않는다. 체크섬이 모든 줄을 덮어 validate-on-migrate가 기동을 막는다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PoolResettingFlywayMigrationStrategy implements FlywayMigrationStrategy {

    @Override
    public void migrate(Flyway flyway) {
        MigrateResult result = flyway.migrate();
        evictConnections(flyway.getConfiguration().getDataSource(), result.migrationsExecuted);
    }

    private static void evictConnections(DataSource dataSource, int migrationsExecuted) {
        HikariDataSource hikariDataSource = DataSourceUnwrapper.unwrap(dataSource, HikariConfigMXBean.class,
                HikariDataSource.class);
        if (hikariDataSource == null) {
            // SimpleDriverDataSource는 getConnection마다 연결을 새로 열고 닫을 때 세션도 끝나 남는 값이 없다.
            if (!(dataSource instanceof SimpleDriverDataSource)) {
                log.warn("Flyway DataSource에서 HikariCP 풀을 찾지 못해 연결을 내보내지 못했습니다. 연결을 다시 쓰는 DataSource면 "
                        + "마이그레이션의 SET SESSION 값이 그 연결에 남을 수 있습니다. dataSource: {}",
                        dataSource.getClass().getName());
            }
            return;
        }
        // 풀이 아직 열리지 않았으면 Flyway가 이 풀에서 연결을 빌리지 않았으므로 내보낼 연결이 없다.
        HikariPoolMXBean pool = hikariDataSource.getHikariPoolMXBean();
        if (pool == null) {
            return;
        }
        pool.softEvictConnections();
        log.info("Flyway 마이그레이션 뒤 커넥션 풀의 연결을 모두 내보냈습니다. 적용한 마이그레이션: {}개", migrationsExecuted);
    }
}
