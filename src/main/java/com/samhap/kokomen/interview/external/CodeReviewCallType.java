package com.samhap.kokomen.interview.external;

/**
 * 코드 리뷰 면접의 LLM 호출 종류. 사용량·실패 로그에서 호출을 구분한다.
 */
public enum CodeReviewCallType {

    // 리뷰 평가(핵심 포인트·코멘트 판정, 리뷰 피드백, 첫 꼬리질문)
    REVIEW,
    // 1·2번째 꼬리질문 답변 채점과 다음 꼬리질문
    ANSWER,
    // 3번째 꼬리질문 답변 채점과 종합 피드백
    END,
}
