package com.samhap.kokomen.interview.domain.codereview;

/**
 * 시드 문제의 출제 여부. 내용을 바꿀 때는 새 code로 문제를 넣고 이전 문제를 INACTIVE로 돌린다.
 */
public enum CodeReviewProblemState {
    ACTIVE,
    INACTIVE,
    ;
}
