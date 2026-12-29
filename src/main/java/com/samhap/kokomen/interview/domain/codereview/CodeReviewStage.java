package com.samhap.kokomen.interview.domain.codereview;

/**
 * 리뷰를 쓰는 단계와, 리뷰 평가가 끝나 꼬리질문에 답하는 단계. 끝난 면접도 FOLLOW_UP이다(목과 같다).
 */
public enum CodeReviewStage {
    REVIEW,
    FOLLOW_UP,
    ;
}
