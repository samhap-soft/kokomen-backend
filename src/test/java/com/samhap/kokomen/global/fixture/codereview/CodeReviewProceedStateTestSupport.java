package com.samhap.kokomen.global.fixture.codereview;

import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;

import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisResponseTimeoutException;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

/**
 * 코드 리뷰 평가 상태(Redis)를 테스트에서 만든다. 값은 운영 코드(CodeReviewProceedStateStore)로 쓴다. 시도 id를 주지 않으면
 * {@value #ATTEMPT_ID}의 상태다. TTL이 지나 사라진 상태는 {@link #expire}로 키를 지워 만든다. 읽을 때는 저장 형식(상태:시도 id)에서
 * 상태 부분만 꺼낸다.
 */
@Component
public class CodeReviewProceedStateTestSupport {

    public static final String ATTEMPT_ID = "test-attempt";

    private static final String ATTEMPT_SEPARATOR = ":";

    private final CodeReviewProceedStateStore stateStore;
    private final RedisService redisService;
    private final RedissonClient redissonClient;

    public CodeReviewProceedStateTestSupport(CodeReviewProceedStateStore stateStore, RedisService redisService,
                                             RedissonClient redissonClient) {
        this.stateStore = stateStore;
        this.redisService = redisService;
        this.redissonClient = redissonClient;
    }

    public void markPending(Long interviewId, int step) {
        markPending(interviewId, step, ATTEMPT_ID);
    }

    public void markPending(Long interviewId, int step, String attemptId) {
        stateStore.markPending(interviewId, step, attemptId);
    }

    public void markCompleted(Long interviewId, int step) {
        markPending(interviewId, step);
        stateStore.markCompleted(interviewId, step, ATTEMPT_ID);
    }

    public void markFailed(Long interviewId, int step) {
        markPending(interviewId, step);
        stateStore.markFailed(interviewId, step, ATTEMPT_ID);
    }

    // 워커가 이 시도의 실패를 남긴 것과 같다(평가 상태가 이 시도의 LLM_PENDING일 때만 LLM_FAILED로 바꾼다).
    public void markFailed(Long interviewId, int step, String attemptId) {
        stateStore.markFailed(interviewId, step, attemptId);
    }

    // 평가 상태가 TTL(5분)로 사라진 것과 같다. 진행 락도 같은 TTL이라 이때부터 같은 단계를 다시 낼 수 있다.
    public void expire(Long interviewId, int step) {
        redisService.deleteKey(CodeReviewProceedStateStore.createKey(interviewId, step));
    }

    /**
     * 이 단계의 평가 상태를 쓰면 값은 들어가고 응답만 잃게 한다(응답 시간 초과). 읽기는 그대로 둔다. Redisson은 SET을 다시 보내지 않으므로
     * 쓴 쪽은 값이 들어갔는지 모른 채 Redis 오류를 받는다. BaseTest의 RedissonClient 스파이에 걸고, 스파이는 테스트마다 초기화된다.
     */
    @SuppressWarnings("unchecked")
    public void loseResponseOnWrite(Long interviewId, int step) {
        willAnswer(invocation -> {
            RBucket<Object> bucket = (RBucket<Object>) invocation.callRealMethod();
            return mock(RBucket.class, call -> {
                Object result = invokeOn(bucket, call.getMethod(), call.getArguments());
                if ("set".equals(call.getMethod().getName())) {
                    throw new RedisResponseTimeoutException("Redis 응답을 기다리다 시간이 지났어요.");
                }
                return result;
            });
        }).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(interviewId, step), StringCodec.INSTANCE);
    }

    /**
     * @return 저장된 값의 상태 부분(LLM_PENDING·LLM_FAILED·COMPLETED). 값이 없으면 null
     */
    public String readState(Long interviewId, int step) {
        return readValue(interviewId, step)
                .map(value -> value.split(ATTEMPT_SEPARATOR, 2)[0])
                .orElse(null);
    }

    /**
     * @return 저장된 값 그대로. 값이 없으면 null
     */
    public String readRawValue(Long interviewId, int step) {
        return readValue(interviewId, step).orElse(null);
    }

    private Optional<String> readValue(Long interviewId, int step) {
        return redisService.get(CodeReviewProceedStateStore.createKey(interviewId, step), String.class);
    }

    private static Object invokeOn(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
