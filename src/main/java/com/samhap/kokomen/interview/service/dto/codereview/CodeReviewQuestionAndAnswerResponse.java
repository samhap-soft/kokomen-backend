package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;

/**
 * 답변 채점이 끝난 꼬리질문. questionId는 면접 안 순번(1~3)이다.
 */
public record CodeReviewQuestionAndAnswerResponse(
        Integer questionId,
        String question,
        String answer
) {

    public static CodeReviewQuestionAndAnswerResponse of(CodeReviewQuestion question, CodeReviewAnswer answer) {
        return new CodeReviewQuestionAndAnswerResponse(question.getQuestionOrder(), question.getContent(),
                answer.getContent());
    }
}
