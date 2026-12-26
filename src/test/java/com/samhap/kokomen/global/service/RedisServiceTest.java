package com.samhap.kokomen.global.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willThrow;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.RedisException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

class RedisServiceTest extends BaseTest {

    @Autowired
    private RedisService redisService;

    @Test
    void 같은_키값에_대해_분산락은_하나만_획득할_수_있다() {
        // given
        String lockKey = "test-lock-key";
        Duration ttl = Duration.ofSeconds(10);

        // when
        boolean firstTrial = redisService.acquireLock(lockKey, ttl);
        boolean secondTrial = redisService.acquireLock(lockKey, ttl);

        // then
        assertAll(
                () -> assertThat(firstTrial).isTrue(),
                () -> assertThat(secondTrial).isFalse()
        );
    }

    @Test
    void 분산락을_release하면_다시_획득할_수_있다() {
        // given
        String lockKey = "test-lock-key";
        Duration ttl = Duration.ofSeconds(10);

        // when
        boolean firstTrial = redisService.acquireLock(lockKey, ttl);
        boolean secondTrial = redisService.acquireLock(lockKey, ttl);
        redisService.releaseLock(lockKey);
        boolean retrial = redisService.acquireLock(lockKey, ttl);

        // then
        assertAll(
                () -> assertThat(firstTrial).isTrue(),
                () -> assertThat(secondTrial).isFalse(),
                () -> assertThat(retrial).isTrue()
        );
    }

    // 코드 리뷰 평가 상태처럼 자기 값일 때만 바꿀 때 쓴다. 응답을 잃은 명령을 다시 보내 이미 새 값이면 바꾼 것으로 본다.
    @Test
    void 값이_기대한_값일_때만_새_값과_만료_시간으로_바꾼다() {
        // given
        String key = "test-compare-and-set-key";
        redisService.setValue(key, "before", Duration.ofSeconds(10));

        // when
        boolean mismatched = redisService.compareAndSet(key, "other", "after", Duration.ofMinutes(5));
        String afterMismatch = readValue(key);
        boolean matched = redisService.compareAndSet(key, "before", "after", Duration.ofMinutes(5));
        boolean resent = redisService.compareAndSet(key, "before", "after", Duration.ofMinutes(5));

        // then
        assertAll(
                () -> assertThat(mismatched).isFalse(),
                () -> assertThat(afterMismatch).isEqualTo("before"),
                () -> assertThat(matched).isTrue(),
                () -> assertThat(resent).isTrue(),
                () -> assertThat(readValue(key)).isEqualTo("after"),
                () -> assertThat(redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive())
                        .isGreaterThan(Duration.ofMinutes(4).toMillis())
        );
    }

    @Test
    void 없는_키는_바꾸지_않는다() {
        // given
        String key = "test-compare-and-set-missing-key";

        // when
        boolean changed = redisService.compareAndSet(key, "before", "after", Duration.ofMinutes(5));

        // then
        assertAll(
                () -> assertThat(changed).isFalse(),
                () -> assertThat(readValue(key)).isNull()
        );
    }

    // 진행 락이 그 제출의 값일 때만 상태를 쓴다. 락이 다른 값이거나 없으면(TTL로 풀림) 쓰지 않는다. 만료 시간은 밀리초(PX)로 넘긴다.
    @Test
    void 락이_기대한_값일_때만_다른_키에_값과_만료_시간을_쓴다() {
        // given
        String lockKey = "test-set-if-lock-held-lock";
        String key = "test-set-if-lock-held-key";
        redisService.setValue(key, "before", Duration.ofMinutes(5));
        redisService.acquireLockWithValue(lockKey, "other", Duration.ofMinutes(5));

        // when
        boolean otherLock = redisService.setValueIfLockHeld(lockKey, "mine", key, "after", Duration.ofMinutes(5));
        String afterOtherLock = readValue(key);
        redisService.deleteKey(lockKey);
        boolean noLock = redisService.setValueIfLockHeld(lockKey, "mine", key, "after", Duration.ofMinutes(5));
        String afterNoLock = readValue(key);
        redisService.acquireLockWithValue(lockKey, "mine", Duration.ofMinutes(5));
        boolean held = redisService.setValueIfLockHeld(lockKey, "mine", key, "after", Duration.ofMinutes(5));

        // then
        assertAll(
                () -> assertThat(otherLock).isFalse(),
                () -> assertThat(afterOtherLock).isEqualTo("before"),
                () -> assertThat(noLock).isFalse(),
                () -> assertThat(afterNoLock).isEqualTo("before"),
                () -> assertThat(held).isTrue(),
                () -> assertThat(readValue(key)).isEqualTo("after"),
                () -> assertThat(redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive())
                        .isGreaterThan(Duration.ofMinutes(4).toMillis())
                        .isLessThanOrEqualTo(Duration.ofMinutes(5).toMillis())
        );
    }

    @Test
    void 값이_기대한_값일_때만_지운다() {
        // given
        String key = "test-compare-and-delete-key";
        redisService.setValue(key, "mine", Duration.ofSeconds(10));

        // when
        boolean mismatched = redisService.compareAndDelete(key, "other");
        String afterMismatch = readValue(key);
        boolean matched = redisService.compareAndDelete(key, "mine");

        // then
        assertAll(
                () -> assertThat(mismatched).isFalse(),
                () -> assertThat(afterMismatch).isEqualTo("mine"),
                () -> assertThat(matched).isTrue(),
                () -> assertThat(readValue(key)).isNull()
        );
    }

    // 시스템 설계 API는 자기 경계(진행 락, 채점 상태 조회)에서만 사용자 문구로 바꾼다. 다른 API가 기대는 공용 감싸기는 그대로다.
    @Test
    void Redis_오류는_공용_레디스_예외_문구의_500으로_감싼다() {
        // given
        String lockKey = "test-lock-key";
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(lockKey, StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> redisService.acquireLockWithValue(lockKey, "value", Duration.ofSeconds(10)))
                .isInstanceOf(RedisException.class)
                .hasMessage("레디스 예외 발생")
                .satisfies(exception -> assertThat(((RedisException) exception).getHttpStatusCode())
                        .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR));
    }

    private String readValue(String key) {
        return redisService.get(key, String.class).orElse(null);
    }
}
