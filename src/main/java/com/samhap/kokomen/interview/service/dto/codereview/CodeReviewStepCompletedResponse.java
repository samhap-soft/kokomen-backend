package com.samhap.kokomen.interview.service.dto.codereview;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.tool.InterviewProceedState;

/**
 * 결과가 저장된 제출의 처리 결과(목의 F·V와 같은 모양). 면접의 지금 상태가 아니라 그 제출을 처리한 결과라, 지난 제출을 다시 조회해도
 * 그때의 값이 나온다. stage는 늘 FOLLOW_UP이고, nextQuestionId는 다음 꼬리질문의 면접 안 순번이다. 마지막 답변이면 면접이 끝났고
 * 다음 질문이 없다.
 */
public record CodeReviewStepCompletedResponse(
        InterviewProceedState proceedState,
        InterviewState interviewState,
        CodeReviewStage stage,
        AnswerRank curAnswerRank,
        // 전역 non_null 설정과 달리 null이어도 키를 내보낸다(목 계약: number | null, string | null).
        // 프론트는 next_question_id === null로 마지막 답변의 등급 배지를 보인다.
        @JsonInclude(JsonInclude.Include.ALWAYS)
        Integer nextQuestionId,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        String nextQuestion
) implements CodeReviewStepResultResponse {

    // 리뷰 평가의 결과는 리뷰 등급과 첫 꼬리질문이다.
    public static CodeReviewStepCompletedResponse reviewed(CodeReviewInterview codeReviewInterview,
                                                           CodeReviewQuestion firstQuestion) {
        return new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED, InterviewState.IN_PROGRESS,
                CodeReviewStage.FOLLOW_UP, codeReviewInterview.getReviewAnswerRank(), firstQuestion.getQuestionOrder(),
                firstQuestion.getContent());
    }

    // 1·2번째 꼬리질문 답변의 결과는 그 답의 등급과 다음 꼬리질문이다. 그때 면접은 진행 중이었다.
    public static CodeReviewStepCompletedResponse answered(CodeReviewAnswer answer, CodeReviewQuestion nextQuestion) {
        return new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED, InterviewState.IN_PROGRESS,
                CodeReviewStage.FOLLOW_UP, answer.getAnswerRank(), nextQuestion.getQuestionOrder(),
                nextQuestion.getContent());
    }

    // 마지막 답변의 결과는 그 답의 등급이고, 면접이 끝나 다음 질문이 없다.
    public static CodeReviewStepCompletedResponse finished(CodeReviewAnswer lastAnswer) {
        return new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED, InterviewState.FINISHED,
                CodeReviewStage.FOLLOW_UP, lastAnswer.getAnswerRank(), null, null);
    }
}
