package com.samhap.kokomen.interview.service.core;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.service.AnswerService;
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

    @Transactional
    public InterviewProceedResult proceedOrEndInterviewByBedrockFlowAsync(
            Long memberId,
            QuestionAndAnswers questionAndAnswers,
            LlmResponse llmResponse,
            Long interviewId
    ) {
        Interview interview = interviewService.readInterview(interviewId);
        InterviewProceedResult result = saveProceedResult(questionAndAnswers, llmResponse, interview);
        if (memberId != null) {
            chargeAnswerToken(memberId);
        }
        // 점수 UPDATE는 부르는 즉시 회원 행 쓰기 잠금을 잡으므로 차감 뒤에 더한다. 이유는 chargeAnswerToken에 적었다.
        if (memberId != null && !result.isInProgress()) {
            memberService.addScore(memberId, interview.getTotalScore());
        }
        return result;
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
     * useTokens는 REQUIRES_NEW라 호출하는 즉시 따로 커밋되어, 이후 이 트랜잭션이 롤백돼도 돌아오지 않는다. 그래서 응답 해석과
     * 저장을 모두 끝낸 뒤 차감한다. 면접 평가처럼 커밋 때로 미뤄진 UPDATE도 flush로 먼저 실행해 저장에 실패한 진행에는
     * 과금하지 않는다. 토큰이 부족해 차감이 실패하면 저장한 진행 결과도 함께 롤백된다.
     *
     * <p>차감 전에 회원 행을 쓰면 안 된다. 쓴 행의 락은 커밋 때까지 남는데, 차감은 그동안 토큰 락을 기다린다. 토큰 구매는 토큰 락을 쥔 채
     * token_purchase INSERT의 FK 검사로 회원 행 S 락을 기다리므로, 회원 행 X 락을 쥔 채 토큰 락을 기다리면 두 쪽이 서로를 기다리다 토큰
     * 락 대기 시간이 지나 차감이 실패한다. 회원 점수 UPDATE(MemberService#addScore)는 부르는 즉시 그 락을 잡으므로 차감 뒤에 더한다.
     */
    private void chargeAnswerToken(Long memberId) {
        entityManager.flush();
        tokenFacadeService.useTokens(memberId, InterviewMode.ANSWER_TOKEN_COST);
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
