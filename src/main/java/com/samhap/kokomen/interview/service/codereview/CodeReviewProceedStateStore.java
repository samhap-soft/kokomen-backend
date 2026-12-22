package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.TEMPORARILY_UNAVAILABLE;

import com.samhap.kokomen.global.exception.RedisException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import java.time.Duration;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 코드 리뷰 평가 상태(Redis). 키는 면접 id와 단계다. 단계는 리뷰 평가가 {@value #REVIEW_STEP}이고 꼬리질문 답변 채점이 질문 순번(1~3)이다.
 * 기존 면접(질문 PK 기준)·시스템 설계 키와 접두사를 나눠 다른 폴링이 이 키를 읽지 않는다.
 *
 * <p>값은 상태(LLM_PENDING·LLM_FAILED·COMPLETED)와 그 제출의 시도 id다({@code LLM_PENDING:<시도 id>}). 제출을 준비할 때마다 새 시도
 * id로 LLM_PENDING을 쓰고, 워커는 값이 자기 시도의 LLM_PENDING일 때만 결과를 저장하고 COMPLETED·LLM_FAILED로 바꾼다. 진행 락과 이 값이
 * TTL로 풀린 뒤 같은 단계를 다시 냈으면 앞 시도의 워커는 저장도, 실패 기록도 하지 않는다.
 *
 * <p>워커가 결과 저장을 커밋한 뒤에 COMPLETED를 쓰므로, 결과가 저장됐는지는 이 값이 아니라 DB가 정한다. 조회와 폴링은 DB를 먼저 본다.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class CodeReviewProceedStateStore {

    public static final String KEY_PREFIX = "code-review:proceed:state:";
    public static final Duration TTL = Duration.ofSeconds(300);
    public static final int REVIEW_STEP = 0;

    private static final String ATTEMPT_SEPARATOR = ":";

    private final RedisService redisService;

    public static String createKey(Long interviewId, int step) {
        return KEY_PREFIX + interviewId + ":" + step;
    }

    /**
     * 새 시도의 LLM_PENDING을 지금 트랜잭션 안에서(커밋 전에) 쓴다. 그래서 제출본이 커밋돼 보일 때는 이미 LLM_PENDING이고, 면접 조회와
     * 폴링이 그사이 앞 시도의 LLM_FAILED나 빈 기록을 보지 않는다. 트랜잭션이 커밋되지 않으면(롤백, 커밋 실패) 이 시도의 값만 지운다. 이
     * 값이 덮은 앞 시도의 LLM_FAILED는 되살리지 않는다(기록 없음은 다시 낼 수 있는 상태다).
     *
     * <p>같은 단계에 평가 중인 시도가 없는지는 부르는 쪽이 code_review_interview 행 잠금 안에서 먼저 본다.
     *
     * @throws IllegalStateException       트랜잭션 밖에서 불렀다(되돌리기를 걸 수 없어 쓰지 않는다)
     * @throws ServiceUnavailableException Redis 오류로 쓰지 못했으면 사용자 문구의 503(원인은 RedisException)
     */
    public void markPendingInTransaction(Long interviewId, int step, String attemptId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    discardPendingQuietly(interviewId, step, attemptId);
                }
            }
        });
        markPending(interviewId, step, attemptId);
    }

    /**
     * 이 시도의 LLM_PENDING을 쓴다. 제출 준비는 되돌리기를 거는 {@link #markPendingInTransaction}을 쓴다.
     *
     * @throws ServiceUnavailableException Redis 오류로 쓰지 못했으면 사용자 문구의 503(원인은 RedisException)
     */
    public void markPending(Long interviewId, int step, String attemptId) {
        try {
            redisService.setValue(createKey(interviewId, step), createValue(InterviewProceedState.LLM_PENDING,
                    attemptId), TTL);
        } catch (RedisException e) {
            throw new ServiceUnavailableException(TEMPORARILY_UNAVAILABLE.getMessage(), e);
        }
    }

    /**
     * @return 값이 이 시도의 LLM_PENDING이라 COMPLETED로 바꿨으면 true. 다른 시도의 값이거나 값이 없으면 바꾸지 않고 false
     */
    public boolean markCompleted(Long interviewId, int step, String attemptId) {
        return replacePending(interviewId, step, attemptId, InterviewProceedState.COMPLETED);
    }

    /**
     * @return 값이 이 시도의 LLM_PENDING이라 LLM_FAILED로 바꿨으면 true. 다른 시도의 값이거나 값이 없으면 바꾸지 않고 false
     */
    public boolean markFailed(Long interviewId, int step, String attemptId) {
        return replacePending(interviewId, step, attemptId, InterviewProceedState.LLM_FAILED);
    }

    private boolean replacePending(Long interviewId, int step, String attemptId, InterviewProceedState state) {
        return redisService.compareAndSet(createKey(interviewId, step),
                createValue(InterviewProceedState.LLM_PENDING, attemptId), createValue(state, attemptId), TTL);
    }

    /**
     * 워커가 결과를 저장하기 전에, 이 시도가 아직 그 단계를 평가 중인 시도(값이 자기 LLM_PENDING)인지 본다. 다시 낸 제출이 새 시도를
     * 썼거나 값이 TTL로 사라졌으면 낡은 시도다.
     *
     * @throws CodeReviewStaleEvaluationException 낡은 시도다. 저장·차감·실패 기록을 하지 않는다
     */
    void verifyCurrentAttempt(Long interviewId, int step, String attemptId) {
        String pending = createValue(InterviewProceedState.LLM_PENDING, attemptId);
        boolean current = redisService.get(createKey(interviewId, step), String.class)
                .map(pending::equals)
                .orElse(false);
        if (!current) {
            throw new CodeReviewStaleEvaluationException("지금 시도가 아닙니다. interviewId: " + interviewId
                    + ", step: " + step + ", attemptId: " + attemptId);
        }
    }

    // 되돌리기가 원래 예외를 덮지 않도록 실패는 WARN만 남긴다. 남은 LLM_PENDING은 TTL이 지나면 사라진다.
    private void discardPendingQuietly(Long interviewId, int step, String attemptId) {
        try {
            redisService.compareAndDelete(createKey(interviewId, step),
                    createValue(InterviewProceedState.LLM_PENDING, attemptId));
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 대기 상태 되돌리기 실패 - interviewId: {}, step: {}, attemptId: {}", interviewId, step,
                    attemptId, e);
        }
    }

    /**
     * 결과가 저장되지 않은 단계의 평가 상태. Redis 오류는 내부 문구(레디스 예외 발생)의 500 대신 사용자 문구의 503으로 바꾼다. 면접 조회는
     * 이 예외를 받아 기본값으로 견딘다. 워커의 기록(COMPLETED·LLM_FAILED)은 워커가 오류를 따로 처리하므로 그대로 둔다.
     *
     * @throws ServiceUnavailableException Redis 오류로 읽지 못했으면 사용자 문구의 503(원인은 RedisException)
     */
    public CodeReviewEvaluationState findState(Long interviewId, int step) {
        try {
            Optional<InterviewProceedState> state = redisService.get(createKey(interviewId, step), String.class)
                    .map(CodeReviewProceedStateStore::readState);
            return CodeReviewEvaluationState.from(state);
        } catch (RedisException e) {
            throw new ServiceUnavailableException(TEMPORARILY_UNAVAILABLE.getMessage(), e);
        }
    }

    private static String createValue(InterviewProceedState state, String attemptId) {
        return state.name() + ATTEMPT_SEPARATOR + attemptId;
    }

    private static InterviewProceedState readState(String value) {
        int separator = value.indexOf(ATTEMPT_SEPARATOR);
        return InterviewProceedState.valueOf(separator < 0 ? value : value.substring(0, separator));
    }
}
