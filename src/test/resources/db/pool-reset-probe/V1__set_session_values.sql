-- PoolResettingFlywayMigrationStrategyTest 전용 마이그레이션이다. 운영 마이그레이션(db/migration)이 아니다.
-- 운영 V53·V54처럼 Flyway 연결에 세션 값을 걸고, 그 연결의 id를 남긴다. 값은 기본값(REPEATABLE READ, 50초, 1년)과 다르게 둔다.
-- 세션 값만 바꾼다. 같은 MySQL을 쓰는 다른 테스트에 닿는 SET GLOBAL·SET PERSIST는 쓰지 않는다.
SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED;
SET SESSION innodb_lock_wait_timeout = 7;
SET SESSION lock_wait_timeout = 13;

CREATE TABLE pool_reset_probe
(
    connection_id BIGINT UNSIGNED NOT NULL
);

INSERT INTO pool_reset_probe (connection_id)
SELECT CONNECTION_ID();
