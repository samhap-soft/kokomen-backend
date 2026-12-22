package com.samhap.kokomen.global.fixture.mysql;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 테스트 MySQL의 performance_schema로 서버가 실제로 실행한 문장과 기다리는 잠금을 본다. Hibernate 통계는 JPQL 벌크 DML(DELETE ...)을
 * 세지 않고, 잠금을 기다리는 스레드는 자바 쪽에서 소켓 읽기로만 보여 둘 다 서버에서 읽는다. 지금 연결의 스키마(테스트 DB)만 본다.
 *
 * <p>동시성 테스트가 "다른 트랜잭션이 이 행의 잠금을 기다린다"를 확인한 뒤에 다음 단계로 넘어가게 해, 순서를 시간이 아니라 상태로 정한다.
 */
@Component
public class MySqlPerformanceSchemaProbe {

    private final JdbcTemplate jdbcTemplate;

    public MySqlPerformanceSchemaProbe(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 지금까지 실행한 문장 가운데 정규화한 SQL(DIGEST_TEXT, 예: {@code DELETE FROM `code_review_comment` WHERE ...})이 패턴에 맞는
     * 것의 수. 동작 앞뒤로 읽어 차이를 센다.
     *
     * @param digestTextPattern LIKE 패턴
     */
    public long countStatements(String digestTextPattern) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(COUNT_STAR), 0)
                FROM performance_schema.events_statements_summary_by_digest
                WHERE SCHEMA_NAME = DATABASE() AND DIGEST_TEXT LIKE ?
                """, Long.class, digestTextPattern);
        return count == null ? 0 : count;
    }

    /**
     * 이 테이블의 행 잠금을 기다리는 트랜잭션이 있는지.
     */
    public boolean hasLockWait(String tableName) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM performance_schema.data_locks
                WHERE OBJECT_SCHEMA = DATABASE() AND OBJECT_NAME = ? AND LOCK_STATUS = 'WAITING'
                """, Long.class, tableName);
        return count != null && count > 0;
    }
}
