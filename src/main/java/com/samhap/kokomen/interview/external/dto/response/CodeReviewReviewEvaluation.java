package com.samhap.kokomen.interview.external.dto.response;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewGrade;
import java.util.List;

/**
 * 서버가 검사를 마친 리뷰 평가. points는 문제의 핵심 포인트 순서, comments는 코멘트 번호 순서이고 모든 핵심 포인트·코멘트가 하나씩 있다.
 * 핵심 포인트를 짚었는지(found)와 짚은 코멘트 번호는 코멘트 판정과 총평 판정(found_in_summary)으로 서버가 정한 값이다.
 */
public record CodeReviewReviewEvaluation(
        List<PointResult> points,
        List<CommentResult> comments,
        String feedback,
        String firstQuestion
) {

    public CodeReviewReviewEvaluation {
        points = List.copyOf(points);
        comments = List.copyOf(comments);
    }

    public int foundCount() {
        return Math.toIntExact(points.stream()
                .filter(PointResult::found)
                .count());
    }

    public int validExtraCount() {
        return Math.toIntExact(comments.stream()
                .filter(comment -> comment.verdict() == CodeReviewCommentVerdict.VALID_EXTRA)
                .count());
    }

    // LLM은 판정만 하고 등급은 서버가 판정으로 계산한다.
    public AnswerRank rank() {
        return CodeReviewGrade.calculate(points.size(), foundCount(), validExtraCount());
    }

    /**
     * @param matchedCommentNos 이 포인트를 짚은(MATCHED) 코멘트 번호(오름차순). 총평에서만 짚었으면 비어 있다
     */
    public record PointResult(
            int pointNo,
            boolean found,
            List<Integer> matchedCommentNos
    ) {

        public PointResult {
            matchedCommentNos = List.copyOf(matchedCommentNos);
        }
    }

    /**
     * @param matchedPointNos MATCHED이면 짚은 핵심 포인트 번호(오름차순, 1개 이상), 아니면 비어 있다
     */
    public record CommentResult(
            int commentNo,
            CodeReviewCommentVerdict verdict,
            List<Integer> matchedPointNos,
            String reason
    ) {

        public CommentResult {
            matchedPointNos = List.copyOf(matchedPointNos);
        }
    }
}
