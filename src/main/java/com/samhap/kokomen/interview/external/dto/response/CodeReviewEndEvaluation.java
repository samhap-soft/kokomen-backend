package com.samhap.kokomen.interview.external.dto.response;

import com.samhap.kokomen.answer.domain.AnswerRank;

/**
 * 서버가 검사를 마친 3번째(마지막) 꼬리질문 답변 채점과 종합 피드백. totalFeedback은 종합 평가 세 필드를 한 단락으로 이어
 * interview.total_feedback 한도로 자른 값이다.
 */
public record CodeReviewEndEvaluation(
        AnswerRank rank,
        String feedback,
        String totalFeedback
) {
}
