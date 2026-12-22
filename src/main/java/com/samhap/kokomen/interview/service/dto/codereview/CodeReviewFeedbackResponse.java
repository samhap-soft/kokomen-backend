package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;

/**
 * 리포트의 꼬리질문 답변 피드백 하나. questionId는 면접 안 순번(1~3)이다.
 */
public record CodeReviewFeedbackResponse(
        Integer questionId,
        String question,
        String answer,
        AnswerRank answerRank,
        String answerFeedback
) {

    public static CodeReviewFeedbackResponse of(CodeReviewQuestion question, CodeReviewAnswer answer) {
        return new CodeReviewFeedbackResponse(question.getQuestionOrder(), question.getContent(), answer.getContent(),
                answer.getAnswerRank(), answer.getFeedback());
    }
}
