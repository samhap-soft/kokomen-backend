package com.samhap.kokomen.interview.service.infra;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.external.AnswerFeedbackBedrockClient;
import com.samhap.kokomen.interview.external.InterviewProceedBedrockClient;
import com.samhap.kokomen.interview.external.dto.response.BedrockConverseResponse;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.core.InterviewProceedService;
import com.samhap.kokomen.interview.service.question.QuestionService;
import com.samhap.kokomen.interview.tool.InterviewProceedResult;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.interview.tool.QuestionAndAnswers;
import com.samhap.kokomen.token.service.TokenFacadeService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 기존 면접(V2) 답변 처리 워커. 요청 스레드가 진행 상태를 LLM_PENDING으로 두고 작업을 맡기면, 워커가 트랜잭션 밖에서 LLM을 부르고 진행
 * 결과를 저장(회원은 같은 트랜잭션에서 답변 토큰 차감)한 뒤 COMPLETED를 쓴다. 이어지는 질문이면 답변 피드백 작업을 같은 실행기에 다시 낸다.
 *
 * <p>답변 처리와 피드백 모두 제출 시각부터 시작 마감(AsyncConfig.BEDROCK_FLOW_START_DEADLINE) 안에 시작하지 못하면 LLM을 부르지 않는다.
 * 답변 처리는 LLM_FAILED로 끝내 다시 내게 하고(진행 락이 아직 이 제출의 것일 때만 쓴다), 피드백은 ERROR만 남기고 치운다(그 답변의 피드백은
 * 빈다).
 */
@Slf4j
@Service
public class InterviewProceedBedrockFlowAsyncService {

    private final InterviewProceedService interviewProceedService;
    private final QuestionService questionService;
    private final TokenFacadeService tokenFacadeService;
    private final InterviewProceedBedrockClient interviewProceedBedrockClient;
    private final AnswerFeedbackBedrockClient answerFeedbackBedrockClient;
    private final RedisService redisService;
    private final ThreadPoolTaskExecutor executor;
    private final BedrockFlowStartDeadline proceedStartDeadline;
    private final BedrockFlowStartDeadline feedbackStartDeadline;

    public InterviewProceedBedrockFlowAsyncService(
            InterviewProceedService interviewProceedService,
            QuestionService questionService,
            TokenFacadeService tokenFacadeService,
            InterviewProceedBedrockClient interviewProceedBedrockClient,
            AnswerFeedbackBedrockClient answerFeedbackBedrockClient,
            RedisService redisService,
            @Qualifier("bedrockFlowCallbackExecutor")
            ThreadPoolTaskExecutor bedrockFlowCallbackExecutor,
            MeterRegistry meterRegistry) {
        this.interviewProceedService = interviewProceedService;
        this.questionService = questionService;
        this.tokenFacadeService = tokenFacadeService;
        this.interviewProceedBedrockClient = interviewProceedBedrockClient;
        this.answerFeedbackBedrockClient = answerFeedbackBedrockClient;
        this.redisService = redisService;
        this.executor = bedrockFlowCallbackExecutor;
        this.proceedStartDeadline = new BedrockFlowStartDeadline(meterRegistry,
                BedrockFlowStartDeadline.INTERVIEW_FLOW);
        this.feedbackStartDeadline = new BedrockFlowStartDeadline(meterRegistry,
                BedrockFlowStartDeadline.ANSWER_FEEDBACK_FLOW);
    }

    public void proceedInterviewByBedrockFlowAsync(Long memberId, QuestionAndAnswers questionAndAnswers,
                                                   Long interviewId, String lockKey, String lockValue) {
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        String interviewProceedStateKey = InterviewProceedFacadeService.createInterviewProceedStateKey(interviewId,
                questionAndAnswers.readCurQuestion().getId());

        redisService.setValue(interviewProceedStateKey, InterviewProceedState.LLM_PENDING.name(),
                Duration.ofSeconds(300));

        try {
            long submittedNanos = proceedStartDeadline.submittedAt();
            executor.execute(() -> processBedrockProceed(memberId, questionAndAnswers, interviewId, lockKey, lockValue,
                    interviewProceedStateKey, mdcContext, submittedNanos));
        } catch (Exception e) {
            log.error("Bedrock 비동기 작업 제출 실패 - {}", interviewProceedStateKey, e);
            if (e instanceof TaskRejectedException) {
                proceedStartDeadline.recordRejected();
            }
            redisService.setValue(interviewProceedStateKey, InterviewProceedState.LLM_FAILED.name(),
                    Duration.ofSeconds(300));
            redisService.releaseLockSafely(lockKey, lockValue);
            throw e;
        }
    }

    private void processBedrockProceed(Long memberId, QuestionAndAnswers questionAndAnswers, Long interviewId,
                                       String lockKey, String lockValue, String interviewProceedStateKey,
                                       Map<String, String> mdcContext, long submittedNanos) {
        try {
            setMdcContext(mdcContext);
            Duration waited = proceedStartDeadline.recordStart(submittedNanos);
            if (proceedStartDeadline.isExpired(waited)) {
                log.error("Bedrock 답변 처리 시작 마감 초과로 LLM 없이 실패 - flow: {}, interviewId: {}, "
                                + "interviewProceedStateKey: {}, waitedMillis: {}", proceedStartDeadline.flow(),
                        interviewId, interviewProceedStateKey, waited.toMillis());
                markDeadlineFailedIfLockHeld(interviewProceedStateKey, lockKey, lockValue);
                return;
            }
            BedrockConverseResponse llmResponse = interviewProceedBedrockClient.requestToBedrock(questionAndAnswers);
            log.info("Bedrock 응답 받음 interviewProceedStateKey={}", interviewProceedStateKey);

            InterviewProceedResult result = proceedOrEnd(memberId, questionAndAnswers, llmResponse, interviewId);

            if (result.isInProgress() && interviewProceedService.isVoiceMode(interviewId)) {
                redisService.setValue(interviewProceedStateKey, InterviewProceedState.TTS_PENDING.name(),
                        Duration.ofSeconds(300));
                createNextQuestionTtsAndUploadToS3(memberId, interviewProceedStateKey, result);
            }

            if (result.isInProgress()) {
                requestAndSaveAnswerFeedbackAsync(questionAndAnswers, mdcContext,
                        result.getCurAnswer().getAnswerRank(), result.getCurAnswer().getId());
            }

            // TTS 실패 시 createNextQuestionTtsAndUploadToS3가 이미 TTS_FAILED로 set했으므로 덮어쓰지 않음
            String currentState = redisService.get(interviewProceedStateKey, String.class).orElse(null);
            if (!InterviewProceedState.TTS_FAILED.name().equals(currentState)) {
                redisService.setValue(interviewProceedStateKey, InterviewProceedState.COMPLETED.name(),
                        Duration.ofSeconds(300));
            }
        } catch (Exception ex) {
            log.error("Bedrock API 호출 실패 - {}", interviewProceedStateKey, ex);
            redisService.setValue(interviewProceedStateKey, InterviewProceedState.LLM_FAILED.name(),
                    Duration.ofSeconds(300));
        } finally {
            // 성공/실패 양쪽에서 정확히 한 번만 해제한다.
            redisService.releaseLockSafely(lockKey, lockValue);
            MDC.clear();
        }
    }

    // 시작 마감을 넘긴 제출은 진행 락(넘겨받은 락 키, 비회원은 IP 키)이 아직 이 제출의 값일 때만 LLM_FAILED를 쓴다. 큐에서 진행 락 TTL(5분)보다
    // 오래 기다리는 사이 락이 풀려 다시 낸 제출(다른 인스턴스일 수 있다)이 락을 잡았으면, 그 제출의 상태(LLM_PENDING·COMPLETED)를 덮지
    // 않는다. 폴링은 Redis 값을 먼저 믿으므로 덮으면 커밋된 답이 실패로 보인다. 락이 비었으면 쓰지 않는다. 이 제출의 LLM_PENDING은 락을 잡은
    // 뒤에 300초로 써서 곧 만료되고, 상태가 없으면 폴링이 DB로 판정한다. 쓰는 도중 Redis 오류는 WARN만 남기고 일반 실패 경로(무조건
    // LLM_FAILED)로 넘기지 않는다.
    private void markDeadlineFailedIfLockHeld(String interviewProceedStateKey, String lockKey, String lockValue) {
        try {
            if (!redisService.setValueIfLockHeld(lockKey, lockValue, interviewProceedStateKey,
                    InterviewProceedState.LLM_FAILED.name(), Duration.ofSeconds(300))) {
                log.warn("진행 락이 이 제출의 것이 아니라 시작 마감 실패를 기록하지 않았습니다(또는 기록했는지 확인하지 못했습니다) - "
                        + "interviewProceedStateKey: {}", interviewProceedStateKey);
            }
        } catch (RuntimeException e) {
            log.warn("시작 마감 실패 상태 기록 실패 - interviewProceedStateKey: {}", interviewProceedStateKey, e);
        }
    }

    // 회원은 토큰 락을 잡고 같은 트랜잭션에서 차감하는 저장, 비회원은 락과 차감이 없는 저장이다.
    private InterviewProceedResult proceedOrEnd(Long memberId, QuestionAndAnswers questionAndAnswers,
                                                BedrockConverseResponse llmResponse, Long interviewId) {
        if (memberId == null) {
            return interviewProceedService.proceedOrEndGuestInterviewByBedrockFlowAsync(questionAndAnswers,
                    llmResponse, interviewId);
        }
        return interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(memberId, questionAndAnswers,
                llmResponse, interviewId);
    }

    private void createNextQuestionTtsAndUploadToS3(Long memberId, String interviewProceedStateKey,
                                                    InterviewProceedResult result) {
        try {
            questionService.createAndUploadQuestionVoice(result.getNextQuestion());
        } catch (Exception e) {
            log.error("TTS 생성 실패 - 인터뷰 진행 자체는 정상 완료됨. interviewProceedStateKey={}",
                    interviewProceedStateKey, e);
            redisService.setValue(interviewProceedStateKey, InterviewProceedState.TTS_FAILED.name(),
                    Duration.ofSeconds(300));
            return;
        }
        if (memberId != null) {
            chargeQuestionVoiceToken(memberId, interviewProceedStateKey);
        }
    }

    // 음성은 이미 올라갔으므로 차감이 실패해도 TTS_FAILED로 기록하지 않는다. 사용자는 음성을 정상으로 받고,
    // 받지 못한 음성 토큰은 이 로그로 추적한다. 진행 저장이 커밋된 뒤 트랜잭션 밖에서 부르므로 따로 커밋하는 useTokens를 쓴다.
    private void chargeQuestionVoiceToken(Long memberId, String interviewProceedStateKey) {
        try {
            tokenFacadeService.useTokens(memberId, InterviewMode.VOICE.getQuestionVoiceTokenCost());
        } catch (Exception e) {
            log.error("TTS 성공 후 음성 토큰 차감 실패 - 음성은 정상 제공됨. memberId={}, interviewProceedStateKey={}",
                    memberId, interviewProceedStateKey, e);
        }
    }

    // TODO: 답변 피드백 요청 또는 저장 실패 시 처리 고려하기
    private void requestAndSaveAnswerFeedbackAsync(QuestionAndAnswers questionAndAnswers,
                                                   Map<String, String> mdcContext,
                                                   AnswerRank curAnswerRank, Long curAnswerId) {
        try {
            long submittedNanos = feedbackStartDeadline.submittedAt();
            executor.execute(() -> {
                try {
                    setMdcContext(mdcContext);
                    Duration waited = feedbackStartDeadline.recordStart(submittedNanos);
                    if (feedbackStartDeadline.isExpired(waited)) {
                        log.error("답변 피드백 시작 마감 초과로 LLM 없이 건너뜀 - flow: {}, answerId: {}, waitedMillis: {}",
                                feedbackStartDeadline.flow(), curAnswerId, waited.toMillis());
                        return;
                    }
                    String feedback = answerFeedbackBedrockClient.requestAnswerFeedback(questionAndAnswers, curAnswerRank);
                    interviewProceedService.saveAnswerFeedback(curAnswerId, feedback);
                } catch (Exception e) {
                    log.error("답변 피드백 Bedrock 호출 실패 curAnswerId={}", curAnswerId, e);
                } finally {
                    MDC.clear();
                }
            });
        } catch (Exception e) {
            log.error("답변 피드백 비동기 작업 제출 실패 curAnswerId={}", curAnswerId, e);
            if (e instanceof TaskRejectedException) {
                feedbackStartDeadline.recordRejected();
            }
        }
    }

    private void setMdcContext(Map<String, String> mdcContext) {
        if (mdcContext != null) {
            MDC.setContextMap(mdcContext);
        }
    }
}
