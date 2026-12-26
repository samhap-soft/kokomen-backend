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
import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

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

    public InterviewProceedBedrockFlowAsyncService(
            InterviewProceedService interviewProceedService,
            QuestionService questionService,
            TokenFacadeService tokenFacadeService,
            InterviewProceedBedrockClient interviewProceedBedrockClient,
            AnswerFeedbackBedrockClient answerFeedbackBedrockClient,
            RedisService redisService,
            @Qualifier("bedrockFlowCallbackExecutor")
            ThreadPoolTaskExecutor bedrockFlowCallbackExecutor) {
        this.interviewProceedService = interviewProceedService;
        this.questionService = questionService;
        this.tokenFacadeService = tokenFacadeService;
        this.interviewProceedBedrockClient = interviewProceedBedrockClient;
        this.answerFeedbackBedrockClient = answerFeedbackBedrockClient;
        this.redisService = redisService;
        this.executor = bedrockFlowCallbackExecutor;
    }

    public void proceedInterviewByBedrockFlowAsync(Long memberId, QuestionAndAnswers questionAndAnswers,
                                                   Long interviewId, String lockKey, String lockValue) {
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        String interviewProceedStateKey = InterviewProceedFacadeService.createInterviewProceedStateKey(interviewId,
                questionAndAnswers.readCurQuestion().getId());

        redisService.setValue(interviewProceedStateKey, InterviewProceedState.LLM_PENDING.name(),
                Duration.ofSeconds(300));

        try {
            executor.execute(() -> processBedrockProceed(memberId, questionAndAnswers, interviewId, lockKey, lockValue,
                    interviewProceedStateKey, mdcContext));
        } catch (Exception e) {
            log.error("Bedrock 비동기 작업 제출 실패 - {}", interviewProceedStateKey, e);
            redisService.setValue(interviewProceedStateKey, InterviewProceedState.LLM_FAILED.name(),
                    Duration.ofSeconds(300));
            redisService.releaseLockSafely(lockKey, lockValue);
            throw e;
        }
    }

    private void processBedrockProceed(Long memberId, QuestionAndAnswers questionAndAnswers, Long interviewId,
                                       String lockKey, String lockValue, String interviewProceedStateKey,
                                       Map<String, String> mdcContext) {
        try {
            setMdcContext(mdcContext);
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
            executor.execute(() -> {
                try {
                    setMdcContext(mdcContext);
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
        }
    }

    private void setMdcContext(Map<String, String> mdcContext) {
        if (mdcContext != null) {
            MDC.setContextMap(mdcContext);
        }
    }
}
