package com.samhap.kokomen.global.fixture.codereview;

import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.willAnswer;

import com.samhap.kokomen.global.aop.DistributedLockAspect;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

/**
 * 진행 락과 평가 상태가 TTL로 풀린 뒤의 겹침(앞 시도의 저장 트랜잭션과 다시 낸 제출)을 순서를 정해 재현한다.
 * <ol>
 *     <li>저장 트랜잭션을 정한 자리에 세운다. 토큰 차감이 토큰 락을 잡기 직전(flush 뒤, 커밋 전)이나, 저장 스레드가 평가 상태를 처음
 *     읽기 직전(행 잠금 직후, 쓰기 전)이다.</li>
 *     <li>다시 낸 제출을 {@value #RESUBMISSION_THREAD} 스레드에서 시작하고, 그 제출이 면접을 읽었거나(평가 상태를 읽는 신호) 끝났거나
 *     code_review_interview 행 잠금을 기다리기 시작할 때까지(performance_schema) 기다린다.</li>
 *     <li>저장 트랜잭션을 풀어 커밋시킨다.</li>
 * </ol>
 * 넘어가는 시점을 시간이 아니라 상태로 정한다. 시간 한도({@link #TIMEOUT})는 멈춘 테스트를 끝내는 데만 쓴다. 스텁은 BaseTest의
 * RedissonClient 스파이에 걸고, 스파이는 테스트마다 초기화된다.
 */
@Component
public class CodeReviewRaceTestSupport {

    public static final String WORKER_THREAD = "code-review-worker";
    public static final String RESUBMISSION_THREAD = "code-review-resubmission";
    public static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final String CODE_REVIEW_INTERVIEW_TABLE = "code_review_interview";
    private static final String TOKEN_LOCK_PREFIX = "token";

    private final RedissonClient redissonClient;
    private final MySqlPerformanceSchemaProbe performanceSchemaProbe;

    public CodeReviewRaceTestSupport(RedissonClient redissonClient,
                                     MySqlPerformanceSchemaProbe performanceSchemaProbe) {
        this.redissonClient = redissonClient;
        this.performanceSchemaProbe = performanceSchemaProbe;
    }

    public static ExecutorService newWorkerExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, WORKER_THREAD));
    }

    public static ExecutorService newResubmissionExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, RESUBMISSION_THREAD));
    }

    /**
     * 이 회원의 토큰 차감(TokenFacadeService.useTokens)이 토큰 락을 잡기 직전에 멈추게 한다. 저장 서비스는 저장을 flush한 뒤에
     * 차감하므로, 멈춘 저장 트랜잭션은 쓴 행의 잠금을 쥐고 커밋 전이다.
     */
    public Pause pauseTokenCharge(Long memberId) {
        Pause pause = new Pause();
        willAnswer(invocation -> {
            pause.pauseHere();
            return invocation.callRealMethod();
        }).given(redissonClient).getLock(DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId));
        return pause;
    }

    /**
     * 저장 스레드({@value #WORKER_THREAD})가 이 단계의 평가 상태를 처음 읽기 직전(Redis를 읽기 전)에 멈추게 한다. 저장 서비스는 면접 행을
     * 잠근 바로 뒤에 지금 시도인지 보므로, 멈춘 저장 트랜잭션은 그 행 잠금만 쥐고 아직 아무것도 쓰지 않았다. 다른 스레드가 읽는 것은
     * 그대로 둔다.
     */
    public Pause pauseFirstStateRead(Long interviewId, int step) {
        Pause pause = new Pause();
        AtomicInteger workerReads = new AtomicInteger();
        willAnswer(invocation -> {
            if (WORKER_THREAD.equals(Thread.currentThread().getName()) && workerReads.incrementAndGet() == 1) {
                pause.pauseHere();
            }
            return invocation.callRealMethod();
        }).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(interviewId, step), StringCodec.INSTANCE);
        return pause;
    }

    /**
     * 부른 스레드가 이 단계의 평가 상태를 n번째로 읽기 직전에 action을 한다. 저장 서비스는 행 잠금 직후와 차감 직전에 지금 시도인지 보므로,
     * 2번째 읽기 앞에서 상태를 바꾸면 그 사이에 상태가 바뀐 경우가 된다.
     */
    public void beforeStateRead(Long interviewId, int step, int nth, Runnable action) {
        Thread caller = Thread.currentThread();
        AtomicInteger callerReads = new AtomicInteger();
        willAnswer(invocation -> {
            if (Thread.currentThread() == caller && callerReads.incrementAndGet() == nth) {
                action.run();
            }
            return invocation.callRealMethod();
        }).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(interviewId, step), StringCodec.INSTANCE);
    }

    /**
     * 다시 낸 제출 스레드가 이 단계의 평가 상태(Redis)를 읽으면 신호를 보낸다. 제출 준비는 면접을 읽은 뒤에 평가 상태를 보므로, 신호가
     * 오면 그 제출은 면접을 이미 읽었다. 다른 스레드(앞 시도의 저장)가 읽는 것은 세지 않는다.
     */
    public CountDownLatch signalStateRead(Long interviewId, int step) {
        CountDownLatch read = new CountDownLatch(1);
        willAnswer(invocation -> {
            if (RESUBMISSION_THREAD.equals(Thread.currentThread().getName())) {
                read.countDown();
            }
            return invocation.callRealMethod();
        }).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(interviewId, step), StringCodec.INSTANCE);
        return read;
    }

    /**
     * 다시 낸 제출이 면접을 읽었거나 code_review_interview 행 잠금을 기다리기 시작할 때까지 기다린다. 잠그지 않고 읽는 구현이면 앞의
     * 것이, 행을 잠가 읽는 구현이면 뒤의 것이 먼저 참이 된다.
     */
    public void awaitReadOrRowLockWait(CountDownLatch read) {
        await().atMost(TIMEOUT)
                .pollInterval(Duration.ofMillis(20))
                .until(() -> read.getCount() == 0 || performanceSchemaProbe.hasLockWait(CODE_REVIEW_INTERVIEW_TABLE));
    }

    /**
     * 다시 낸 제출이 끝났거나 code_review_interview 행 잠금을 기다리기 시작할 때까지 기다린다. 돌아왔을 때 제출이 끝나지 않았으면 그
     * 제출은 행 잠금을 기다리고 있다.
     */
    public void awaitDoneOrRowLockWait(Future<?> resubmission) {
        awaitDoneOrRowLockWait(resubmission, CODE_REVIEW_INTERVIEW_TABLE);
    }

    /**
     * 다른 스레드의 작업이 끝났거나 그 테이블의 행 잠금을 기다리기 시작할 때까지 기다린다.
     */
    public void awaitDoneOrRowLockWait(Future<?> other, String tableName) {
        await().atMost(TIMEOUT)
                .pollInterval(Duration.ofMillis(20))
                .until(() -> other.isDone() || performanceSchemaProbe.hasLockWait(tableName));
    }

    /**
     * 저장(save)을 이 회원의 토큰 차감 직전에 세우고, 그동안 다른 스레드에서 other를 돌린다. other가 끝났거나 tableName 행 잠금을 기다리기
     * 시작하면 저장을 풀고, 두 작업이 끝나기를 기다린다. 어느 쪽이든 실패하면 그 예외를 던진다. 저장이 차감 직전에 서기 전에 끝났으면(실패)
     * other를 돌리지 않고 저장의 결과를 던진다.
     *
     * <p>회원 행을 쓰는 다른 요청(프로필 수정, 탈퇴)이 저장 트랜잭션 도중에 커밋되는 경우를 만든다. 저장이 회원 행을 아직 잠그지 않았으면 other가
     * 먼저 커밋하고, 잠갔으면 other가 그 행을 기다리다 저장이 커밋된 뒤에 커밋한다.
     */
    public void runWhileTokenChargePaused(Long memberId, Runnable save, Runnable other, String tableName)
            throws Exception {
        Pause pause = pauseTokenCharge(memberId);
        ExecutorService saver = Executors.newSingleThreadExecutor();
        ExecutorService otherRunner = Executors.newSingleThreadExecutor();
        try {
            Future<?> saving = saver.submit(save);
            if (!pause.awaitPaused()) {
                saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                throw new IllegalStateException("저장이 토큰 차감 직전에 서지 않았습니다.");
            }
            Future<?> running = otherRunner.submit(other);
            awaitDoneOrRowLockWait(running, tableName);
            pause.release();
            saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            running.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            // 단언이 중간에 실패해도 멈춘 저장을 풀고 두 작업이 끝나기를 기다려, 다음 테스트에 잠금이나 쓰기가 남지 않게 한다.
            pause.release();
            shutdownAndAwait(saver);
            shutdownAndAwait(otherRunner);
        }
    }

    private static void shutdownAndAwait(ExecutorService executorService) throws InterruptedException {
        executorService.shutdown();
        if (!executorService.awaitTermination(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
            executorService.shutdownNow();
        }
    }

    public static final class Pause {

        private final CountDownLatch paused = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        private void pauseHere() throws InterruptedException {
            paused.countDown();
            if (!released.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("멈춘 저장을 풀지 않았습니다.");
            }
        }

        public boolean awaitPaused() throws InterruptedException {
            return paused.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        }

        public void release() {
            released.countDown();
        }
    }
}
