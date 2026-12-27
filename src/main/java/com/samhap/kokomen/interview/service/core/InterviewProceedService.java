package com.samhap.kokomen.interview.service.core;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.service.AnswerService;
import com.samhap.kokomen.global.annotation.DistributedLock;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.tool.InterviewProceedResult;
import com.samhap.kokomen.interview.domain.Question;
import com.samhap.kokomen.interview.tool.QuestionAndAnswers;
import com.samhap.kokomen.interview.external.dto.response.AnswerFeedbackResponse;
import com.samhap.kokomen.interview.external.dto.response.AnswerRankResponse;
import com.samhap.kokomen.interview.external.dto.response.LlmResponse;
import com.samhap.kokomen.interview.external.dto.response.NextQuestionResponse;
import com.samhap.kokomen.interview.external.dto.response.TotalFeedbackResponse;
import com.samhap.kokomen.interview.service.question.QuestionService;
import com.samhap.kokomen.member.service.MemberService;
import com.samhap.kokomen.token.service.TokenFacadeService;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@RequiredArgsConstructor
@Service
public class InterviewProceedService {

    private final MemberService memberService;
    private final InterviewService interviewService;
    private final AnswerService answerService;
    private final QuestionService questionService;
    private final TokenFacadeService tokenFacadeService;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    /**
     * 회원 면접의 진행 결과를 저장하고 답변 토큰 1개를 같은 트랜잭션에서 차감한다. 이 회원의 토큰 락을 트랜잭션보다 먼저 잡고 커밋 뒤에
     * 풀므로, 진행 결과와 차감은 함께 커밋되거나 함께 롤백된다. 마지막 답변이면 면접 총점을 회원 점수에 차감 앞에서 더한다(잠금 순서는
     * chargeAnswerToken에 적었다). 비회원 면접은 {@link #proceedOrEndGuestInterviewByBedrockFlowAsync}로 저장한다.
     */
    @DistributedLock(prefix = TokenFacadeService.TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional
    public InterviewProceedResult proceedOrEndInterviewByBedrockFlowAsync(
            Long memberId,
            QuestionAndAnswers questionAndAnswers,
            LlmResponse llmResponse,
            Long interviewId
    ) {
        Interview interview = interviewService.readInterview(interviewId);
        InterviewProceedResult result = saveProceedResult(questionAndAnswers, llmResponse, interview);
        entityManager.flush();
        if (!result.isInProgress()) {
            memberService.addScore(memberId, interview.getTotalScore());
        }
        chargeAnswerToken(memberId);
        return result;
    }

    /**
     * 비회원 면접의 진행 결과를 저장한다. 차감할 토큰도 점수를 더할 회원도 없어 토큰 락을 잡지 않는다(토큰 락은 회원 id를 키로 쓴다).
     */
    @Transactional
    public InterviewProceedResult proceedOrEndGuestInterviewByBedrockFlowAsync(
            QuestionAndAnswers questionAndAnswers,
            LlmResponse llmResponse,
            Long interviewId
    ) {
        Interview interview = interviewService.readInterview(interviewId);
        return saveProceedResult(questionAndAnswers, llmResponse, interview);
    }

    private InterviewProceedResult saveProceedResult(QuestionAndAnswers questionAndAnswers, LlmResponse llmResponse,
                                                     Interview interview) {
        if (questionAndAnswers.isProceedRequest()) {
            Question nextQuestion = saveNextQuestion(llmResponse, interview);
            Answer curAnswer = saveCurrentAnswerWithoutFeedback(questionAndAnswers, llmResponse);
            return InterviewProceedResult.createInProgress(curAnswer, nextQuestion);
        }
        Answer curAnswer = saveCurrentAnswer(questionAndAnswers, llmResponse);
        evaluateInterview(questionAndAnswers, curAnswer, interview, llmResponse);
        return InterviewProceedResult.createFinished(curAnswer);
    }

    private Question saveNextQuestion(LlmResponse llmResponse, Interview interview) {
        NextQuestionResponse nextQuestionResponse = llmResponse.extractNextQuestionResponse(objectMapper);
        return questionService.saveQuestion(new Question(interview, nextQuestionResponse.nextQuestion()));
    }

    private Answer saveCurrentAnswerWithoutFeedback(QuestionAndAnswers questionAndAnswers, LlmResponse llmResponse) {
        AnswerRankResponse answerRankResponse = llmResponse.extractAnswerRankResponse(objectMapper);
        return answerService.saveAnswer(questionAndAnswers.createCurAnswerWithoutFeedback(answerRankResponse));
    }

    private Answer saveCurrentAnswer(QuestionAndAnswers questionAndAnswers, LlmResponse llmResponse) {
        AnswerFeedbackResponse feedback = llmResponse.extractAnswerFeedbackResponse(objectMapper);
        return answerService.saveAnswer(questionAndAnswers.createCurAnswer(feedback));
    }

    private void evaluateInterview(QuestionAndAnswers questionAndAnswers, Answer curAnswer, Interview interview,
                                   LlmResponse llmResponse) {
        int totalScore = questionAndAnswers.calculateTotalScore(curAnswer.getAnswerRank().getScore());
        TotalFeedbackResponse totalFeedbackResponse = llmResponse.extractTotalFeedbackResponse(objectMapper);
        String composedTotalFeedback = totalFeedbackResponse.composeTotalFeedback();
        if (composedTotalFeedback.isBlank()) {
            throw new ExternalApiException("면접 종합 피드백 응답이 비어있습니다.");
        }
        interview.evaluate(composedTotalFeedback, totalScore);
    }

    /**
     * 진행 결과 저장과 같은 트랜잭션에서 차감한다. 저장 메서드가 트랜잭션보다 먼저 토큰 락을 잡았으므로 여기서는 락을 기다리지 않는다.
     * 저장이나 커밋이 실패한 진행에는 과금되지 않고, 토큰이 모자라 차감이 실패하면 저장한 진행 결과도 함께 롤백된다.
     *
     * <p>잠금 순서는 진행 결과(flush, 면접 평가 UPDATE 포함) → 회원 행(점수 UPDATE) → 토큰 행 → 구매 건이다. 토큰 락 없이 도는 웹훅·결제
     * 복구 지급도 회원 행(구매 INSERT의 FK 검사, S) → 토큰 행 순서라 InnoDB 잠금이 엇갈리지 않는다. 그래서 점수는 차감 앞에 더하고, 그 전에
     * 진행 결과를 flush한다. flush를 빼면 JPQL 점수 UPDATE가 회원 테이블의 대기 변경만 flush해 면접 행 UPDATE가 커밋 때(토큰 뒤)로 밀린다.
     * 토큰 구매·환불은 토큰 락으로 이 트랜잭션 전체와 차례로 돈다.
     */
    private void chargeAnswerToken(Long memberId) {
        tokenFacadeService.useTokensInCurrentTransaction(memberId, InterviewMode.ANSWER_TOKEN_COST);
    }

    public boolean isVoiceMode(Long interviewId) {
        Interview interview = interviewService.readInterview(interviewId);
        return interview.getInterviewMode() == InterviewMode.VOICE;
    }

    @Transactional
    public void saveAnswerFeedback(Long answerId, String answerFeedback) {
        Answer answer = answerService.readById(answerId);
        answer.giveFeedback(answerFeedback);
    }
}
