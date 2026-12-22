package com.samhap.kokomen.interview.external.dto.response;

import com.samhap.kokomen.answer.domain.AnswerRank;

/**
 * 서버가 검사를 마친 1·2번째 꼬리질문 답변 채점. nextQuestion은 다음 꼬리질문이다(비지 않고 질문 컬럼 한도 안).
 */
public record CodeReviewAnswerEvaluation(
        AnswerRank rank,
        String feedback,
        String nextQuestion
) {
}
