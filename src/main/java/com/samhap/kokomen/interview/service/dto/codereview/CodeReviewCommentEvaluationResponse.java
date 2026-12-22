package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import java.util.List;

/**
 * 리포트의 코멘트 판정 하나. matchedPointIds는 MATCHED이면 짚은 핵심 포인트 번호(오름차순), 아니면 빈 배열이다.
 */
public record CodeReviewCommentEvaluationResponse(
        Integer commentId,
        CodeReviewCommentVerdict verdict,
        List<Integer> matchedPointIds,
        String reason
) {

    public static CodeReviewCommentEvaluationResponse from(CodeReviewComment comment) {
        return new CodeReviewCommentEvaluationResponse(comment.getCommentNo(), comment.getVerdict(),
                comment.getMatchedPointNos(), comment.getReason());
    }
}
