package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.interview.external.CodeReviewBedrockClient;
import com.samhap.kokomen.interview.service.codereview.CodeReviewAnswerService.AnswerDraft;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 코드 리뷰 평가 워커(리뷰 평가, 꼬리질문 답변 채점). 시스템 설계 채점 워커와 같은 규칙이다. 요청 스레드는 평가 상태를 LLM_PENDING으로
 * 두고 작업을 맡긴 뒤 바로 돌아간다(202). 워커는 트랜잭션 밖에서 LLM을 부르고, 다른 빈의 트랜잭션으로 저장·차감한 뒤 COMPLETED를 쓴다.
 * 어떤 예외든 LLM_FAILED로 끝나며 그때는 평가 결과를 저장·차감하지 않는다(리뷰 제출본은 준비할 때 이미 저장돼 다시 낼 때 쓴다).
 * 저장 커밋 뒤 COMPLETED 기록만 실패한 경우는 결과가 남고, 폴링이 DB를 먼저 봐 COMPLETED를 준다. 평가하는 동안 리뷰를 다시 내 버린
 * 평가({@link CodeReviewStaleEvaluationException})는 새 제출본의 평가 상태를 덮지 않도록 LLM_FAILED를 남기지 않는다. 진행 락은 제출이 실패하면 제출
 * 스레드가, 제출에 성공하면 워커의 finally가 한 번 푼다. LLM_FAILED를 남길 때마다 그 단계의 연속 실패 횟수를 세고, 저장하면 지운다.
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

    public CodeReviewEvaluationAsyncService(CodeReviewReviewService reviewService,
                                            CodeReviewAnswerService answerService,
                                            CodeReviewBedrockClient bedrockClient,
                                            CodeReviewProceedStateStore stateStore,
                                            CodeReviewProceedFailureCounter failureCounter,
                                            SystemDesignProceedLock proceedLock,
                                            @Qualifier("bedrockFlowCallbackExecutor")
                                            ThreadPoolTaskExecutor bedrockFlowCallbackExecutor) {
        this.reviewService = reviewService;
        this.answerService = answerService;
        this.bedrockClient = bedrockClient;
        this.stateStore = stateStore;
        this.failureCounter = failureCounter;
        this.proceedLock = proceedLock;
        this.executor = bedrockFlowCallbackExecutor;
    }

    /**
     * 리뷰 평가 상태를 LLM_PENDING으로 두고 워커에 맡긴다. 이 실행기에는 TaskDecorator가 없어 제출 스레드의 MDC를 직접 넘긴다.
     * 상태 기록이나 제출이 실패하면(Redis 오류, 큐 포화) LLM_FAILED 기록을 시도하고 락을 푼 뒤 예외를 던지지 않는다.
     *
     * @param lockValue 요청 스레드가 잡은 진행 락의 값. 넘긴 뒤에는 이 서비스가 푼다
     */
    public void submitReview(ReviewDraft draft, String lockValue) {
        submit(draft.interviewId(), CodeReviewProceedStateStore.REVIEW_STEP, draft.memberId(), lockValue,
                () -> reviewService.saveEvaluation(draft, bedrockClient.evaluateReview(draft.command())));
    }

    /**
     * 꼬리질문 답변 채점 상태(그 질문 순번)를 LLM_PENDING으로 두고 워커에 맡긴다. 1·2번째 답변은 답변 채점과 다음 꼬리질문, 3번째 답변은
     * 마지막 답변 채점과 종합 피드백이다. 실패 처리는 {@link #submitReview}와 같다.
     *
     * @param lockValue 요청 스레드가 잡은 진행 락의 값. 넘긴 뒤에는 이 서비스가 푼다
     */
    public void submitAnswer(AnswerDraft draft, String lockValue) {
        submit(draft.interviewId(), draft.questionOrder(), draft.memberId(), lockValue, () -> evaluateAnswer(draft));
    }

    private void evaluateAnswer(AnswerDraft draft) {
        if (draft.isLast()) {
            answerService.saveLastAnswer(draft, bedrockClient.evaluateEnd(draft.command()));
            return;
        }
        answerService.saveAnswer(draft, bedrockClient.evaluateAnswer(draft.command()));
    }

    private void submit(Long interviewId, int step, Long memberId, String lockValue, Runnable evaluation) {
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        try {
            stateStore.markPending(interviewId, step);
            executor.execute(() -> evaluate(interviewId, step, memberId, lockValue, mdcContext, evaluation));
        } catch (RuntimeException e) {
            log.error("코드 리뷰 평가 작업 제출 실패 - interviewId: {}, step: {}, memberId: {}", interviewId, step, memberId,
                    e);
            markFailedQuietly(interviewId, step, memberId);
            proceedLock.release(memberId, lockValue);
        }
    }

    private void evaluate(Long interviewId, int step, Long memberId, String lockValue, Map<String, String> mdcContext,
                          Runnable evaluation) {
        try {
            restoreMdc(mdcContext);
            evaluation.run();
            failureCounter.clear(interviewId, step);
            stateStore.markCompleted(interviewId, step);
        } catch (CodeReviewStaleEvaluationException e) {
            // 평가하는 동안 다시 낸 리뷰가 있다. 평가 상태와 실패 횟수는 새 제출본의 것이라 건드리지 않는다.
            log.warn("다시 낸 리뷰라 앞 평가를 버립니다 - interviewId: {}, step: {}, memberId: {}", interviewId, step,
                    memberId);
        } catch (Exception e) {
            log.error("코드 리뷰 평가 실패 - interviewId: {}, step: {}, memberId: {}", interviewId, step, memberId, e);
            markFailedQuietly(interviewId, step, memberId);
        } finally {
            proceedLock.release(memberId, lockValue);
            MDC.clear();
        }
    }

    // 실패 기록마저 실패하면(Redis 오류) 상태가 LLM_PENDING이나 없음으로 남는다. 폴링은 TTL이 지나거나 키가 없으면 LLM_FAILED로 본다.
    // 같은 단계의 연속 실패 횟수도 센다. 횟수 기록은 Redis 오류를 삼키므로 락 해제를 막지 않는다.
    private void markFailedQuietly(Long interviewId, int step, Long memberId) {
        try {
            stateStore.markFailed(interviewId, step);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 상태 기록 실패 - interviewId: {}, step: {}", interviewId, step, e);
        }
        failureCounter.recordFailure(interviewId, step, memberId);
    }

    private static void restoreMdc(Map<String, String> mdcContext) {
        if (mdcContext != null) {
            MDC.setContextMap(mdcContext);
        }
    }
}
