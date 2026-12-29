package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;

/**
 * 낸 리뷰 코멘트. commentId는 면접 안에서 제출 순서대로 붙인 번호(1부터)다. 판정은 리포트에서만 따로 준다.
 */
public record CodeReviewCommentResponse(
        Integer commentId,
        Integer startLine,
        Integer endLine,
        String body
) {

    public static CodeReviewCommentResponse from(CodeReviewComment comment) {
        return new CodeReviewCommentResponse(comment.getCommentNo(), comment.getStartLine(), comment.getEndLine(),
                comment.getBody());
    }
}
