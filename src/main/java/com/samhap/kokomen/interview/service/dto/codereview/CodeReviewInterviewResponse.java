package com.samhap.kokomen.interview.service.dto.codereview;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.InterviewType;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import java.util.List;

/**
 * 새로고침해도 이어서 진행할 수 있는 면접 상태 전부(기획안 5.2, 목의 G 함수와 같은 모양). review·curQuestionId·curQuestion은 목처럼
 * null이어도 키를 내보낸다. 프론트가 {@code null !== review}로 리뷰를 냈는지 본다. curAnswerProceedState는 리뷰 단계면 리뷰 평가 상태,
 * 꼬리질문 단계면 현재 질문에 낸 답변의 상태(NONE, LLM_PENDING, LLM_FAILED)이고, 끝난 면접은 null이라 전역 non_null 설정으로 키가 빠진다.
 */
public record CodeReviewInterviewResponse(
        Long interviewId,
        InterviewType interviewType,
        InterviewState interviewState,
        CodeReviewDifficulty difficulty,
        CodeReviewStage stage,
        CodeReviewProblemResponse problem,
        // 전역 non_null 설정과 달리 null이어도 키를 내보낸다(목 계약: object | null, number | null, string | null).
        @JsonInclude(JsonInclude.Include.ALWAYS)
        CodeReviewReviewResponse review,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        Integer curQuestionId,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        String curQuestion,
        List<CodeReviewQuestionAndAnswerResponse> prevQuestionsAndAnswers,
        int curQuestionCount,
        int maxQuestionCount,
        String curAnswerProceedState
) {

    /**
     * @param review                낸 리뷰. 리뷰를 내기 전에는 null이다
     * @param curQuestionId         현재 꼬리질문 순번. 리뷰 단계와 끝난 면접에서는 null이다
     * @param curQuestion           현재 꼬리질문 문장. curQuestionId가 null이면 null이다
     * @param curQuestionCount      리뷰를 냈으면 1 + 채점이 끝난 답변 수 + 현재 질문에 낸 답변이 평가 중이거나 실패했으면 1
     * @param curAnswerProceedState 끝난 면접에서는 null이다
     */
    public static CodeReviewInterviewResponse of(
            CodeReviewInterview codeReviewInterview,
            CodeReviewReviewResponse review,
            Integer curQuestionId,
            String curQuestion,
            List<CodeReviewQuestionAndAnswerResponse> prevQuestionsAndAnswers,
            int curQuestionCount,
            String curAnswerProceedState
    ) {
        Interview interview = codeReviewInterview.getInterview();
        return new CodeReviewInterviewResponse(
                interview.getId(),
                interview.getInterviewType(),
                interview.getInterviewState(),
                codeReviewInterview.getProblem().getDifficulty(),
                codeReviewInterview.getStage(),
                CodeReviewProblemResponse.from(codeReviewInterview.getProblem()),
                review,
                curQuestionId,
                curQuestion,
                prevQuestionsAndAnswers,
                curQuestionCount,
                CodeReviewInterview.MAX_QUESTION_COUNT,
                curAnswerProceedState
        );
    }
}
