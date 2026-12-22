package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.List;

/**
 * 낸 리뷰. 평가 중이거나 평가에 실패한 리뷰도 같은 모양이고, 프론트는 실패한 리뷰를 이것으로 다시 낸다.
 *
 * @param comments 시작 줄, 그다음 comment_id 순서
 */
public record CodeReviewReviewResponse(
        List<CodeReviewCommentResponse> comments,
        String summary
) {

    public static CodeReviewReviewResponse of(CodeReviewInterview codeReviewInterview,
                                              List<CodeReviewComment> comments) {
        return new CodeReviewReviewResponse(comments.stream()
                .map(CodeReviewCommentResponse::from)
                .toList(), codeReviewInterview.getReviewSummary());
    }
}
