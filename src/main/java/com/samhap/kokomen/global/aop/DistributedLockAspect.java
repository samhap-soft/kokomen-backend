package com.samhap.kokomen.global.aop;

import com.samhap.kokomen.global.annotation.DistributedLock;
import com.samhap.kokomen.global.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.core.annotation.Order;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;

/**
 * {@code @DistributedLock} 메서드를 Redisson 락으로 감싼다. 트랜잭션 어드바이저보다 바깥({@code @Order(0)})이라 같은 메서드에
 * {@code @Transactional}이 있으면 "락 → 트랜잭션 시작 → 본문 → 커밋 → 락 해제" 순서다.
 *
 * <p>해제는 본문이 끝난 뒤의 일이라 그 결과를 바꾸지 않는다. 보유 여부를 먼저 묻지 않고 바로 unlock을 시도한다. 보유 확인이 Redis 오류로
 * 실패해 unlock을 건너뛰면 워치독이 락을 계속 늘려 같은 키의 다음 요청이 모두 막히는데, unlock을 시도하면 Redisson이 그 자리에서 갱신을
 * 멈춰 실패해도 30초 안에 풀린다. 해제에 실패하면(응답 유실, 이미 만료) ERROR를 남기고, 본문이 성공했으면 결과를 그대로 돌려준다. 본문이
 * 예외로 끝났으면 그 예외에 해제 실패를 덧붙여 던진다. 이미 커밋된 저장·결제·환불을 해제 실패 때문에 실패로 알리지 않으려는 것이다.
 */
@Slf4j
@Order(0)
@Aspect
@Component
@RequiredArgsConstructor
public class DistributedLockAspect {

    private static final String LOCK_KEY_PREFIX = "lock:";
    private static final ExpressionParser PARSER = new SpelExpressionParser();

    private final RedissonClient redissonClient;

    @Around("@annotation(distributedLock)")
    public Object around(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) throws Throwable {
        String lockKey = resolveLockKey(joinPoint, distributedLock);
        RLock lock = redissonClient.getLock(lockKey);

        boolean acquired;
        if (distributedLock.leaseTime() == -1) {
            acquired = lock.tryLock(distributedLock.waitTime(), distributedLock.timeUnit());
        } else {
            acquired = lock.tryLock(distributedLock.waitTime(), distributedLock.leaseTime(), distributedLock.timeUnit());
        }

        if (!acquired) {
            throw new BadRequestException("현재 다른 요청을 처리 중입니다. 잠시 후 다시 시도해주세요.");
        }

        Object result;
        try {
            result = joinPoint.proceed();
        } catch (Throwable methodFailure) {
            unlock(lock, lockKey, methodFailure);
            throw methodFailure;
        }
        unlock(lock, lockKey, null);
        return result;
    }

    private static void unlock(RLock lock, String lockKey, Throwable methodFailure) {
        try {
            lock.unlock();
        } catch (RuntimeException releaseFailure) {
            log.error("분산 락 해제 실패 - lockKey: {}, 메서드 결과: {}", lockKey,
                    methodFailure == null ? "성공" : "실패", releaseFailure);
            if (methodFailure != null) {
                methodFailure.addSuppressed(releaseFailure);
            }
        }
    }

    private String resolveLockKey(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        String[] parameterNames = signature.getParameterNames();
        Object[] args = joinPoint.getArgs();

        EvaluationContext context = new StandardEvaluationContext();
        for (int i = 0; i < parameterNames.length; i++) {
            context.setVariable(parameterNames[i], args[i]);
        }

        Object resolvedKey = PARSER.parseExpression(distributedLock.key()).getValue(context);
        if (resolvedKey == null) {
            throw new BadRequestException("분산 락 키를 생성할 수 없습니다.");
        }
        return createLockKey(distributedLock.prefix(), resolvedKey);
    }

    /**
     * {@code @DistributedLock}이 잡는 RLock의 키다. 애너테이션 밖에서 같은 락을 직접 잡는 곳(결제 복구 스케줄러)도
     * 키를 다시 조립하지 않고 이 메서드를 쓴다. 한쪽 형식만 바뀌면 서로 다른 락을 잡아 상호 배제가 조용히 깨진다.
     */
    public static String createLockKey(String prefix, Object key) {
        return LOCK_KEY_PREFIX + prefix + ":" + key;
    }
}
