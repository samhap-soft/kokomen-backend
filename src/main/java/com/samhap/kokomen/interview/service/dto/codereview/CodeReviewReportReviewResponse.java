package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.List;

/**
 * 리포트의 리뷰. 면접 조회의 review(코멘트·총평)에 리뷰 등급과 피드백을 더한다.
 *
 * @param comments 시작 줄, 그다음 comment_id 순서
 */
public record CodeReviewReportReviewResponse(
        List<CodeReviewCommentResponse> comments,
        String summary,
        AnswerRank answerRank,
        String answerFeedback
) {

    public static CodeReviewReportReviewResponse of(CodeReviewInterview codeReviewInterview,
                                                    List<CodeReviewComment> comments) {
        return new CodeReviewReportReviewResponse(comments.stream()
                .map(CodeReviewCommentResponse::from)
                .toList(), codeReviewInterview.getReviewSummary(), codeReviewInterview.getReviewAnswerRank(),
                codeReviewInterview.getReviewFeedback());
    }
}
