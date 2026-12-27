package com.samhap.kokomen.global.fixture.codereview;

import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.willAnswer;

import com.samhap.kokomen.global.aop.DistributedLockAspect;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 진행 락과 평가 상태가 TTL로 풀린 뒤의 겹침(앞 시도의 저장 트랜잭션과 다시 낸 제출)을 순서를 정해 재현한다.
 * <ol>
 *     <li>저장 트랜잭션을 정한 자리에 세운다. 토큰 차감 직전(flush 뒤, 커밋 전)이나, 저장 스레드가 평가 상태를 처음 읽기 직전(행
 *     잠금 직후, 쓰기 전)이다.</li>
 *     <li>다시 낸 제출을 {@value #RESUBMISSION_THREAD} 스레드에서 시작하고, 그 제출이 면접을 읽었거나(평가 상태를 읽는 신호) 끝났거나
 *     code_review_interview 행 잠금을 기다리기 시작할 때까지(performance_schema) 기다린다.</li>
 *     <li>저장 트랜잭션을 풀어 커밋시킨다.</li>
 * </ol>
 * 넘어가는 시점을 시간이 아니라 상태로 정한다. 시간 한도({@link #TIMEOUT})는 멈춘 테스트를 끝내는 데만 쓴다. 스텁은 BaseTest의
 * RedissonClient 스파이에 걸고, 스파이는 테스트마다 초기화된다.
 *
 * <p>토큰 락(lock:token:회원 id)에 거는 도우미는 기존 면접·시스템 설계 저장 테스트도 쓴다. 저장 메서드는 트랜잭션보다 먼저 토큰 락을 잡고,
 * 트랜잭션 안의 차감이 그 락을 쥐고 있는지 다시 본다(같은 키로 getLock). 그래서 "트랜잭션 안에서 처음 부른 getLock"이 차감 직전이다.
 */
@Component
public class CodeReviewRaceTestSupport {

    public static final String WORKER_THREAD = "code-review-worker";
    public static final String RESUBMISSION_THREAD = "code-review-resubmission";
    public static final Duration TIMEOUT = Duration.ofSeconds(10);
    public static final String INJECTED_COMMIT_FAILURE = "주입한 커밋 실패";
    public static final String INJECTED_RELEASE_FAILURE = "주입한 락 해제 실패";

    private static final String CODE_REVIEW_INTERVIEW_TABLE = "code_review_interview";
    private static final String MEMBER_TABLE = "member";
    private static final String TOKEN_LOCK_PREFIX = "token";

    private final RedissonClient redissonClient;
    private final MySqlPerformanceSchemaProbe performanceSchemaProbe;
    private final DataSource dataSource;

    public CodeReviewRaceTestSupport(RedissonClient redissonClient,
                                     MySqlPerformanceSchemaProbe performanceSchemaProbe,
                                     DataSource dataSource) {
        this.redissonClient = redissonClient;
        this.performanceSchemaProbe = performanceSchemaProbe;
        this.dataSource = dataSource;
    }

    public static ExecutorService newWorkerExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, WORKER_THREAD));
    }

    public static ExecutorService newResubmissionExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, RESUBMISSION_THREAD));
    }

    /**
     * 이 회원의 토큰 차감 직전에 멈추게 한다. 트랜잭션 안에서 부른 토큰 락 getLock에서만 선다. 저장 서비스는 저장을 flush한 뒤에(마지막
     * 답변은 점수 UPDATE까지 한 뒤에) 차감하므로, 멈춘 저장 트랜잭션은 쓴 행의 잠금을 쥐고 커밋 전이다. 저장 메서드가 트랜잭션보다 먼저
     * 잡는 토큰 락(트랜잭션 밖, DB 잠금 없음)에서는 서지 않는다.
     */
    public Pause pauseTokenCharge(Long memberId) {
        Pause pause = new Pause();
        willAnswer(invocation -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                pause.pauseHere();
            }
            return invocation.callRealMethod();
        }).given(redissonClient).getLock(DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId));
        return pause;
    }

    /**
     * 이 회원의 토큰을 차감한 저장 트랜잭션의 커밋을 실패시킨다. 트랜잭션 안에서 토큰 락 getLock을 처음 부를 때 한 번만, 그 트랜잭션에
     * beforeCommit에서 {@code IllegalStateException("주입한 커밋 실패")}를 던지는 동기화를 건다. 그래서 같은 단계를 다시 저장하면 두 번째
     * 저장은 성공한다. 차감이 따로 커밋되는 구조(REQUIRES_NEW)면 저장만 롤백되고 차감은 남는다.
     */
    public void failCommitAfterTokenCharge(Long memberId) {
        AtomicBoolean registered = new AtomicBoolean();
        willAnswer(invocation -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && registered.compareAndSet(false, true)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        throw new IllegalStateException(INJECTED_COMMIT_FAILURE);
                    }
                });
            }
            return invocation.callRealMethod();
        }).given(redissonClient).getLock(DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId));
    }

    /**
     * 이 회원의 토큰을 차감한 저장 트랜잭션을 커밋 직전(beforeCommit)에 세운다. 트랜잭션 안에서 토큰 락 getLock을 처음 부를 때 한 번만 건다.
     */
    public Pause pauseBeforeCommitAfterTokenCharge(Long memberId) {
        Pause pause = new Pause();
        AtomicBoolean registered = new AtomicBoolean();
        willAnswer(invocation -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && registered.compareAndSet(false, true)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        try {
                            pause.pauseHere();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                    }
                });
            }
            return invocation.callRealMethod();
        }).given(redissonClient).getLock(DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId));
        return pause;
    }

    /**
     * 이 락의 첫 해제(unlock)를 실제로 한 뒤 Redis 오류를 던지게 한다. 해제 명령은 Redis에 닿았는데 응답을 잃은 경우다. 두 번째 해제부터는
     * 그대로다. 돌려준 수는 해제를 부른 횟수다.
     *
     * @param lockKey DistributedLockAspect.createLockKey로 만든 RLock 이름
     */
    public AtomicInteger failLockReleaseOnce(String lockKey) {
        AtomicInteger unlockCalls = new AtomicInteger();
        willAnswer(invocation -> failingFirstUnlock((RLock) invocation.callRealMethod(), unlockCalls))
                .given(redissonClient).getLock(lockKey);
        return unlockCalls;
    }

    public static String tokenLockKey(Long memberId) {
        return DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId);
    }

    private static RLock failingFirstUnlock(RLock lock, AtomicInteger unlockCalls) {
        return (RLock) Proxy.newProxyInstance(RLock.class.getClassLoader(), new Class<?>[]{RLock.class},
                (proxy, method, args) -> {
                    boolean unlock = "unlock".equals(method.getName()) && method.getParameterCount() == 0;
                    Object result;
                    try {
                        result = method.invoke(lock, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if (unlock && unlockCalls.incrementAndGet() == 1) {
                        throw new RedisException(INJECTED_RELEASE_FAILURE);
                    }
                    return result;
                });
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
     *
     * @return 저장을 풀 때 other가 아직 끝나지 않았으면(저장이 쥔 tableName 행 잠금을 기다리고 있었으면) true. 어느 순서로 커밋됐는지를
     *         테스트가 단언에 쓴다
     */
    public boolean runWhileTokenChargePaused(Long memberId, Runnable save, Runnable other, String tableName)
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
            boolean otherWaited = !running.isDone();
            pause.release();
            saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            running.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return otherWaited;
        } finally {
            // 단언이 중간에 실패해도 멈춘 저장을 풀고 두 작업이 끝나기를 기다려, 다음 테스트에 잠금이나 쓰기가 남지 않게 한다.
            pause.release();
            shutdownAndAwait(saver);
            shutdownAndAwait(otherRunner);
        }
    }

    /**
     * 저장(save)을 이 회원의 토큰 차감 직전에 세우고, 그때 이 행들에 걸린 행 잠금 수를 센 뒤 풀어 저장이 끝나기를 기다린다. 저장이 차감
     * 전에 어떤 행을 이미 썼는지(잠금 순서)를 본다.
     *
     * @param rows 테이블 이름과 행 id(LOCK_DATA)를 번갈아 적은 것
     * @return rows의 행 순서대로 센 잠금 수
     */
    public List<Long> countRowLocksAtTokenCharge(Long memberId, Runnable save, String... rows) throws Exception {
        Pause pause = pauseTokenCharge(memberId);
        ExecutorService saver = Executors.newSingleThreadExecutor();
        try {
            Future<?> saving = saver.submit(save);
            if (!pause.awaitPaused()) {
                saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                throw new IllegalStateException("저장이 토큰 차감 직전에 서지 않았습니다.");
            }
            List<Long> lockCounts = new ArrayList<>();
            for (int index = 0; index < rows.length; index += 2) {
                lockCounts.add(performanceSchemaProbe.countLocks(rows[index], rows[index + 1]));
            }
            pause.release();
            saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return lockCounts;
        } finally {
            pause.release();
            shutdownAndAwait(saver);
        }
    }

    /**
     * 토큰 락 없이 도는 웹훅·결제 복구 지급(구매 INSERT → 유료 토큰 UPDATE)을 테스트 연결로 흉내 내, 지급 트랜잭션이 회원 행 S 락(구매
     * INSERT의 FK 검사)을 쥔 동안 save를 돌린다. save가 끝났거나 회원 행 잠금을 기다리기 시작하면 같은 연결로 유료 토큰을 grantCount만큼
     * 늘리고 커밋한 뒤 save가 끝나기를 기다린다. 두 트랜잭션이 회원 → 토큰 행 순서로 잠그면 둘 다 성공하고, 엇갈리면 InnoDB가 교착(1213)으로
     * 한쪽을 롤백해 예외가 난다.
     *
     * @return 지급한 구매(token_purchase)의 id
     */
    public long runWhileWebhookGrantHoldsMemberRow(Long memberId, int grantCount, Runnable save) throws Exception {
        ExecutorService saver = Executors.newSingleThreadExecutor();
        Future<?> saving = null;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                long purchaseId = insertGrantedPurchase(connection, memberId, grantCount);
                await().atMost(TIMEOUT)
                        .pollInterval(Duration.ofMillis(20))
                        .until(() -> performanceSchemaProbe.hasGrantedLock(MEMBER_TABLE, "S"));
                saving = saver.submit(save);
                awaitDoneOrRowLockWait(saving, MEMBER_TABLE);
                addPaidTokens(connection, memberId, grantCount);
                connection.commit();
                saving.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                return purchaseId;
            } finally {
                // 단언이 중간에 실패해도 지급 트랜잭션을 끝내고 저장이 끝나기를 기다려, 다음 테스트의 TRUNCATE가 잠금에 막히지 않게 한다.
                connection.rollback();
                if (saving != null) {
                    awaitQuietly(saving);
                }
            }
        } finally {
            shutdownAndAwait(saver);
        }
    }

    private static long insertGrantedPurchase(Connection connection, Long memberId, int grantCount)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO token_purchase (member_id, payment_key, order_id, total_amount, order_name, product_name,
                                            purchase_count, unit_price, remaining_count, state, payment_method)
                VALUES (?, ?, ?, ?, '웹훅 지급', 'TOKEN_10', ?, 100, ?, 'REFUNDABLE', '카드')
                """, Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, memberId);
            statement.setString(2, "webhook-payment-key-" + memberId);
            statement.setString(3, "webhook-order-" + memberId);
            statement.setLong(4, 100L * grantCount);
            statement.setInt(5, grantCount);
            statement.setInt(6, grantCount);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static void addPaidTokens(Connection connection, Long memberId, int grantCount) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE token SET token_count = token_count + ? WHERE member_id = ? AND type = 'PAID'")) {
            statement.setInt(1, grantCount);
            statement.setLong(2, memberId);
            statement.executeUpdate();
        }
    }

    private static void awaitQuietly(Future<?> future) {
        try {
            future.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // 결과와 예외는 본문에서 이미 확인했거나 확인할 것이다. 여기서는 끝나기만 기다린다.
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
