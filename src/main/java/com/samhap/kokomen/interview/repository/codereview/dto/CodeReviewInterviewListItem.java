package com.samhap.kokomen.interview.repository.codereview.dto;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;

/**
 * 기존 면접 목록의 코드 리뷰 행에 쓰는 값. answerCount는 저장된 꼬리질문 답변 수다.
 */
public record CodeReviewInterviewListItem(
        Long interviewId,
        String problemTitle,
        CodeReviewStage stage,
        Long answerCount
) {

    // 목록의 답변 수는 평가가 끝난 리뷰(FOLLOW_UP)를 한 번의 답으로 더한다. 끝난 면접은 리뷰 1 + 꼬리질문 3 = 4다.
    public int displayAnswerCount() {
        int reviewCount = stage == CodeReviewStage.FOLLOW_UP ? 1 : 0;
        return Math.toIntExact(answerCount) + reviewCount;
    }
}
