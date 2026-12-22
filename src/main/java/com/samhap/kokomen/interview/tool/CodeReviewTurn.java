package com.samhap.kokomen.interview.tool;

/**
 * 꼬리질문 한 턴. questionOrder는 면접 안 순번(1~3)이고 answer는 면접자가 낸 그대로다.
 */
public record CodeReviewTurn(
        int questionOrder,
        String question,
        String answer
) {
}
