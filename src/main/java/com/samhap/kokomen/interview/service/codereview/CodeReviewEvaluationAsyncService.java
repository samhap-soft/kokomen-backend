package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.interview.domain.ProceedFailureCause;
import com.samhap.kokomen.interview.external.CodeReviewBedrockClient;
import com.samhap.kokomen.interview.service.codereview.CodeReviewAnswerService.AnswerDraft;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.infra.BedrockFlowStartDeadline;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 코드 리뷰 평가 워커(리뷰 평가, 꼬리질문 답변 채점). 시스템 설계 채점 워커와 같은 규칙이다. 요청 스레드는 준비 트랜잭션 안에서 이 제출의
 * 시도 id로 평가 상태를 LLM_PENDING으로 두고(커밋 전), 작업을 맡긴 뒤 바로 돌아간다(202). 워커는 트랜잭션 밖에서 LLM을 부르고, 다른 빈의
 * 한 트랜잭션으로 저장과 차감을 함께 커밋한 뒤 COMPLETED를 쓴다. 저장은 자기 시도가 지금 시도일 때만 한다. 어떤 예외든 LLM_FAILED로
 * 끝나며 그때는 평가 결과를 저장·차감하지 않는다(리뷰 제출본은 준비할 때 이미 저장돼 다시 낼 때 쓴다). 저장 커밋 뒤 COMPLETED 기록만
 * 실패한 경우는 결과가 남고, 폴링이 DB를 먼저 봐 COMPLETED를 준다. 커밋 뒤 토큰 락 해제만 실패하면 저장 메서드가 결과를 그대로 돌려주므로
 * 실패가 아니다.
 *
 * <p>COMPLETED와 LLM_FAILED는 평가 상태가 자기 시도의 LLM_PENDING일 때만 쓴다. 진행 락과 평가 상태가 TTL로 풀린 뒤 같은 단계를 다시
 * 냈으면, 앞 시도는 저장하지 않고({@link CodeReviewStaleEvaluationException}) 실패해도 새 시도의 상태를 LLM_FAILED로 덮거나 실패 횟수를
 * 늘리지 않는다. 로그만 남긴다. 진행 락은 제출이 실패하면 제출 스레드가, 제출에 성공하면 워커의 finally가 한 번 푼다. LLM_FAILED를 남길
 * 때마다 그 단계의 연속 실패 횟수를 세고, 저장하면 지운다.
 *
 * <p>제출 시각부터 시작 마감(AsyncConfig.BEDROCK_FLOW_START_DEADLINE) 안에 워커가 시작하지 못한 평가는 LLM을 부르지 않고 이 시도의
 * LLM_FAILED로 끝낸다(원인 DEADLINE). 시도 id로 거르므로 그사이 다시 낸 제출의 상태는 건드리지 않는다.
 *
 * <p>실행기와 진행 락은 시스템 설계와 같은 것(bedrockFlowCallbackExecutor, 회원 단위 진행 락)을 쓴다. draft의 command에는 핵심 포인트가
 * 들어 있으므로 로그에는 식별 값만 남긴다.
 */
@Slf4j
@Service
public class CodeReviewEvaluationAsyncService {

    private final CodeReviewReviewService reviewService;
    private final CodeReviewAnswerService answerService;
    private final CodeReviewBedrockClient bedrockClient;
    private final CodeReviewProceedStateStore stateStore;
    private final CodeReviewProceedFailureCounter failureCounter;
    private final SystemDesignProceedLock proceedLock;
    private final ThreadPoolTaskExecutor executor;
    private final BedrockFlowStartDeadline startDeadline;

    public CodeReviewEvaluationAsyncService(CodeReviewReviewService reviewService,
                                            CodeReviewAnswerService answerService,
                                            CodeReviewBedrockClient bedrockClient,
                                            CodeReviewProceedStateStore stateStore,
                                            CodeReviewProceedFailureCounter failureCounter,
                                            SystemDesignProceedLock proceedLock,
                                            @Qualifier("bedrockFlowCallbackExecutor")
                                            ThreadPoolTaskExecutor bedrockFlowCallbackExecutor,
                                            Clock clock,
                                            MeterRegistry meterRegistry) {
        this.reviewService = reviewService;
        this.answerService = answerService;
        this.bedrockClient = bedrockClient;
        this.stateStore = stateStore;
        this.failureCounter = failureCounter;
        this.proceedLock = proceedLock;
        this.executor = bedrockFlowCallbackExecutor;
        this.startDeadline = new BedrockFlowStartDeadline(clock, meterRegistry,
                BedrockFlowStartDeadline.CODE_REVIEW_FLOW);
    }

    /**
     * 리뷰 평가를 워커에 맡긴다. 평가 상태(이 시도의 LLM_PENDING)는 준비할 때 이미 썼다. 이 실행기에는 TaskDecorator가 없어 제출 스레드의
     * MDC를 직접 넘긴다. 제출이 실패하면(큐 포화) 이 시도의 LLM_FAILED 기록을 시도하고 락을 푼 뒤 예외를 던지지 않는다.
     *
     * @param lockValue 요청 스레드가 잡은 진행 락의 값. 넘긴 뒤에는 이 서비스가 푼다
     */
    public void submitReview(ReviewDraft draft, String lockValue) {
        submit(draft.interviewId(), CodeReviewProceedStateStore.REVIEW_STEP, draft.memberId(), draft.attemptId(),
                lockValue, () -> reviewService.saveEvaluation(draft, bedrockClient.evaluateReview(draft.command())));
    }

    /**
     * 꼬리질문 답변 채점을 워커에 맡긴다. 채점 상태(그 질문 순번, 이 시도의 LLM_PENDING)는 준비할 때 이미 썼다. 1·2번째 답변은 답변 채점과
     * 다음 꼬리질문, 3번째 답변은 마지막 답변 채점과 종합 피드백이다. 실패 처리는 {@link #submitReview}와 같다.
     *
     * @param lockValue 요청 스레드가 잡은 진행 락의 값. 넘긴 뒤에는 이 서비스가 푼다
     */
    public void submitAnswer(AnswerDraft draft, String lockValue) {
        submit(draft.interviewId(), draft.questionOrder(), draft.memberId(), draft.attemptId(), lockValue,
                () -> evaluateAnswer(draft));
    }

    private void evaluateAnswer(AnswerDraft draft) {
        if (draft.isLast()) {
            answerService.saveLastAnswer(draft, bedrockClient.evaluateEnd(draft.command()));
            return;
        }
        answerService.saveAnswer(draft, bedrockClient.evaluateAnswer(draft.command()));
    }

    private void submit(Long interviewId, int step, Long memberId, String attemptId, String lockValue,
                        Runnable evaluation) {
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        try {
            Instant submittedAt = startDeadline.submittedAt();
            executor.execute(() -> evaluate(interviewId, step, memberId, attemptId, lockValue, mdcContext,
                    submittedAt, evaluation));
        } catch (RuntimeException e) {
            log.error("코드 리뷰 평가 작업 제출 실패 - interviewId: {}, step: {}, memberId: {}", interviewId, step, memberId,
                    e);
            boolean rejected = e instanceof TaskRejectedException;
            if (rejected) {
                startDeadline.recordRejected();
            }
            markFailedQuietly(interviewId, step, memberId, attemptId,
                    rejected ? ProceedFailureCause.REJECTED : ProceedFailureCause.LLM);
            proceedLock.release(memberId, lockValue);
        }
    }

    private void evaluate(Long interviewId, int step, Long memberId, String attemptId, String lockValue,
                          Map<String, String> mdcContext, Instant submittedAt, Runnable evaluation) {
        try {
            restoreMdc(mdcContext);
            Duration waited = startDeadline.recordStart(submittedAt);
            if (startDeadline.isExpired(waited)) {
                log.error("코드 리뷰 평가 시작 마감 초과로 LLM 없이 실패 - flow: {}, interviewId: {}, step: {}, memberId: {}, "
                        + "waitedMillis: {}", startDeadline.flow(), interviewId, step, memberId, waited.toMillis());
                markFailedQuietly(interviewId, step, memberId, attemptId, ProceedFailureCause.DEADLINE);
                return;
            }
            evaluation.run();
            failureCounter.clear(interviewId, step);
            // 저장은 지금 시도일 때만 했다. 그사이 값이 TTL로 사라졌으면 쓰지 않는다(결과는 DB가 정한다).
            stateStore.markCompleted(interviewId, step, attemptId);
        } catch (CodeReviewStaleEvaluationException e) {
            // 평가하는 동안 같은 단계를 다시 냈다. 평가 상태와 실패 횟수는 지금 시도의 것이라 건드리지 않는다.
            log.warn("지금 시도가 아니라 평가를 버립니다 - interviewId: {}, step: {}, memberId: {}, attemptId: {}",
                    interviewId, step, memberId, attemptId);
        } catch (Exception e) {
            log.error("코드 리뷰 평가 실패 - interviewId: {}, step: {}, memberId: {}", interviewId, step, memberId, e);
            markFailedQuietly(interviewId, step, memberId, attemptId, ProceedFailureCause.LLM);
        } finally {
            proceedLock.release(memberId, lockValue);
            MDC.clear();
        }
    }

    // 평가 상태가 이 시도의 LLM_PENDING일 때만 LLM_FAILED로 바꾸고 그 단계의 연속 실패 횟수를 센다. 다른 시도의 값이거나 값이 없으면
    // 아무것도 바꾸지 않는다. 실패 기록마저 실패하면(Redis 오류) 상태가 LLM_PENDING으로 남고, 폴링은 TTL이 지나면 LLM_FAILED로 본다.
    // 이때는 지금 시도인지 알 수 없어 횟수도 세지 않는다. 횟수 기록은 Redis 오류를 삼키므로 락 해제를 막지 않는다.
    private void markFailedQuietly(Long interviewId, int step, Long memberId, String attemptId,
                                   ProceedFailureCause cause) {
        boolean marked;
        try {
            marked = stateStore.markFailed(interviewId, step, attemptId);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 상태 기록 실패 - interviewId: {}, step: {}", interviewId, step, e);
            return;
        }
        if (!marked) {
            log.warn("지금 시도가 아니라 실패를 기록하지 않습니다 - interviewId: {}, step: {}, memberId: {}, attemptId: {}",
                    interviewId, step, memberId, attemptId);
            return;
        }
        failureCounter.recordFailure(interviewId, step, memberId, cause);
    }

    private static void restoreMdc(Map<String, String> mdcContext) {
        if (mdcContext != null) {
            MDC.setContextMap(mdcContext);
        }
    }
}
