package com.samhap.kokomen.global.aop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.global.annotation.DistributedLock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.slf4j.LoggerFactory;

/**
 * 분산 락의 해제 처리. 락 안의 메서드(저장 트랜잭션 포함)가 끝난 뒤의 해제 실패는 이미 끝난 일의 결과를 바꾸지 않는다. 성공한 메서드는 결과를
 * 그대로 돌려주고 ERROR를 남기며, 실패한 메서드는 원래 예외에 해제 실패를 덧붙인다. 해제 전에 보유 여부를 묻지 않고 바로 unlock을 시도한다.
 * 보유 확인이 Redis 오류로 실패해 unlock을 건너뛰면 워치독이 그 락을 계속 늘려 같은 키의 다음 요청이 모두 막힌다.
 */
class DistributedLockAspectTest {

    private static final String LOCK_KEY = "lock:test:7";

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final RLock lock = mock(RLock.class);
    private final ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
    private final DistributedLockAspect aspect = new DistributedLockAspect(redissonClient);
    private Logger aspectLogger;
    private ListAppender<ILoggingEvent> aspectLogs;

    @BeforeEach
    void setUp() throws InterruptedException {
        MethodSignature signature = mock(MethodSignature.class);
        given(signature.getParameterNames()).willReturn(new String[]{"memberId"});
        given(joinPoint.getSignature()).willReturn(signature);
        given(joinPoint.getArgs()).willReturn(new Object[]{7L});
        given(redissonClient.getLock(LOCK_KEY)).willReturn(lock);
        given(lock.tryLock(3L, TimeUnit.SECONDS)).willReturn(true);
        aspectLogger = (Logger) LoggerFactory.getLogger(DistributedLockAspect.class);
        aspectLogs = new ListAppender<>();
        aspectLogs.start();
        aspectLogger.addAppender(aspectLogs);
    }

    @AfterEach
    void tearDown() {
        aspectLogger.detachAppender(aspectLogs);
    }

    // 해제 명령이 Redis에 닿았는데 응답을 잃은 경우다. 저장 트랜잭션은 이미 커밋됐으므로 결과를 실패로 바꾸지 않는다.
    @Test
    void 커밋_뒤_락_해제가_실패해도_결과를_돌려준다() throws Throwable {
        // given
        given(joinPoint.proceed()).willReturn("저장 결과");
        willThrow(new RedisException("응답을 받지 못했어요.")).given(lock).unlock();

        // when
        Object result = aspect.around(joinPoint, lockAnnotation());

        // then
        assertAll(
                () -> assertThat(result).isEqualTo("저장 결과"),
                () -> verify(lock, times(1)).unlock(),
                () -> assertThat(errorMessages()).singleElement().asString().contains(LOCK_KEY)
        );
    }

    // 워치독이 갱신하지 못해 이미 만료된 락이다. 그동안 다른 요청이 같은 락을 잡았을 수 있어 운영이 알아야 한다.
    @Test
    void 이미_만료된_락을_풀면_ERROR를_남기고_결과를_돌려준다() throws Throwable {
        // given
        given(joinPoint.proceed()).willReturn("저장 결과");
        willThrow(new IllegalMonitorStateException("attempt to unlock lock, not locked by current thread"))
                .given(lock).unlock();

        // when
        Object result = aspect.around(joinPoint, lockAnnotation());

        // then
        assertAll(
                () -> assertThat(result).isEqualTo("저장 결과"),
                () -> assertThat(errorMessages()).singleElement().asString().contains(LOCK_KEY)
        );
    }

    @Test
    void 메서드가_실패하면_원래_예외에_락_해제_실패를_덧붙인다() throws Throwable {
        // given
        IllegalStateException failure = new IllegalStateException("저장에 실패했어요.");
        RedisException releaseFailure = new RedisException("응답을 받지 못했어요.");
        given(joinPoint.proceed()).willThrow(failure);
        willThrow(releaseFailure).given(lock).unlock();

        // when & then
        assertThatThrownBy(() -> aspect.around(joinPoint, lockAnnotation()))
                .isSameAs(failure)
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(releaseFailure));
    }

    @Test
    void 메서드가_실패하고_락을_풀었으면_원래_예외를_그대로_던진다() throws Throwable {
        // given
        IllegalStateException failure = new IllegalStateException("저장에 실패했어요.");
        given(joinPoint.proceed()).willThrow(failure);

        // when & then
        assertThatThrownBy(() -> aspect.around(joinPoint, lockAnnotation()))
                .isSameAs(failure)
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).isEmpty());
        verify(lock, times(1)).unlock();
    }

    @Test
    void 해제_전_보유_확인이_Redis_오류여도_unlock을_시도하고_결과를_돌려준다() throws Throwable {
        // given
        given(joinPoint.proceed()).willReturn("저장 결과");
        given(lock.isHeldByCurrentThread()).willThrow(new RedisException("연결이 끊겼어요.")).willReturn(true);

        // when
        Object result = aspect.around(joinPoint, lockAnnotation());

        // then
        assertAll(
                () -> assertThat(result).isEqualTo("저장 결과"),
                () -> verify(lock, times(1)).unlock()
        );
    }

    @DistributedLock(prefix = "test", key = "#memberId")
    void lockedMethod(Long memberId) {
    }

    private static DistributedLock lockAnnotation() throws NoSuchMethodException {
        return DistributedLockAspectTest.class.getDeclaredMethod("lockedMethod", Long.class)
                .getAnnotation(DistributedLock.class);
    }

    private List<String> errorMessages() {
        return aspectLogs.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }
}
