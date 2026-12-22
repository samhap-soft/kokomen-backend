package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import java.util.List;

/**
 * 꼬리질문 답변 채점에 넣는 리뷰 결과. 핵심 포인트별 찾음/놓침과 판정을 붙인 코멘트, 총평이다. 면접마다 다르므로 user 메시지에 넣는다.
 *
 * @param points   핵심 포인트(번호 순서)
 * @param comments 코멘트(번호 순서)
 */
public record CodeReviewReviewContext(
        List<PointStatus> points,
        List<EvaluatedComment> comments,
        String summary
) {

    public CodeReviewReviewContext {
        points = List.copyOf(points);
        comments = List.copyOf(comments);
    }

    public record PointStatus(
            int pointNo,
            boolean found
    ) {
    }

    /**
     * @param matchedPointNos MATCHED이면 짚은 핵심 포인트 번호, 아니면 비어 있다
     */
    public record EvaluatedComment(
            int commentNo,
            int startLine,
            int endLine,
            String body,
            CodeReviewCommentVerdict verdict,
            List<Integer> matchedPointNos
    ) {

        public EvaluatedComment {
            matchedPointNos = List.copyOf(matchedPointNos);
        }
    }
}
