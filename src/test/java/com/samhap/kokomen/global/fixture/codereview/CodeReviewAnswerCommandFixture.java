package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.EvaluatedComment;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.PointStatus;
import com.samhap.kokomen.interview.tool.CodeReviewTurn;
import java.util.List;

/**
 * 꼬리질문 답변 채점 입력. 리뷰는 목 계약 입력·판정(핵심 1·3 찾음, 2 놓침)이다.
 */
public final class CodeReviewAnswerCommandFixture {

    private CodeReviewAnswerCommandFixture() {
    }

    public static CodeReviewReviewContext reviewContext() {
        return new CodeReviewReviewContext(
                List.of(new PointStatus(1, true), new PointStatus(2, false), new PointStatus(3, true)),
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS.stream()
                        .map(comment -> {
                            CodeReviewInterviewTestSupport.Verdict verdict =
                                    CodeReviewInterviewTestSupport.REVIEW_VERDICTS.get(comment.commentNo());
                            return new EvaluatedComment(comment.commentNo(), comment.startLine(), comment.endLine(),
                                    comment.body(), verdict.verdict(), verdict.matchedPointNos());
                        })
                        .toList(),
                CodeReviewInterviewTestSupport.REVIEW_SUMMARY);
    }

    /**
     * @param questionOrder 지금 답한 꼬리질문 순번(1~3). 앞 순번의 질문·답변은 지난 턴으로 들어간다
     */
    public static CodeReviewAnswerCommand answerOf(int questionOrder, String answer) {
        List<CodeReviewTurn> previousTurns = new java.util.ArrayList<>();
        for (int order = 1; order < questionOrder; order++) {
            previousTurns.add(new CodeReviewTurn(order, CodeReviewInterviewTestSupport.QUESTIONS.get(order - 1),
                    CodeReviewInterviewTestSupport.ANSWERS.get(order - 1)));
        }
        return new CodeReviewAnswerCommand(77L, CodeReviewProblemContextFixture.orderService(), reviewContext(),
                previousTurns, new CodeReviewTurn(questionOrder,
                CodeReviewInterviewTestSupport.QUESTIONS.get(questionOrder - 1), answer));
    }
}
