package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.CommentResult;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.PointResult;
import java.util.List;

/**
 * LLM 스텁이 돌려줄 검사를 마친 평가. 값은 CodeReviewInterviewTestSupport의 목 계약 입력·판정과 같다.
 */
public final class CodeReviewEvaluationFixture {

    private CodeReviewEvaluationFixture() {
    }

    // 핵심 1·3을 짚고 2(동시성)를 놓쳤다. 유효 추가 1개라 리뷰 등급은 B다.
    public static CodeReviewReviewEvaluation review() {
        return new CodeReviewReviewEvaluation(
                List.of(new PointResult(1, true, List.of(2)), new PointResult(2, false, List.of()),
                        new PointResult(3, true, List.of(1))),
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS.stream()
                        .map(comment -> {
                            CodeReviewInterviewTestSupport.Verdict verdict =
                                    CodeReviewInterviewTestSupport.REVIEW_VERDICTS.get(comment.commentNo());
                            return new CommentResult(comment.commentNo(), verdict.verdict(),
                                    verdict.matchedPointNos(), verdict.reason());
                        })
                        .toList(),
                CodeReviewInterviewTestSupport.REVIEW_FEEDBACK,
                CodeReviewInterviewTestSupport.QUESTIONS.get(0));
    }
}
