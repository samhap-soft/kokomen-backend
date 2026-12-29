package com.samhap.kokomen.interview.domain.codereview;

/**
 * 코멘트 판정. MATCHED는 핵심 포인트를 짚은 지적, VALID_EXTRA는 핵심 포인트에는 없지만 영향이 있는 맞는 지적, MINOR는
 * 사소한 지적, INVALID는 틀렸거나 근거가 없는 지적이다. 판정은 LLM이 하고 등급은 서버가 판정으로 계산한다(CodeReviewGrade).
 */
public enum CodeReviewCommentVerdict {
    MATCHED,
    VALID_EXTRA,
    MINOR,
    INVALID,
    ;
}
