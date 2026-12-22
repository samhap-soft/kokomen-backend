package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewFixtureBuilder;
import java.util.List;
import org.junit.jupiter.api.Test;

class CodeReviewCommentTest {

    // 판정은 문제 id와 함께 남겨, 운영자가 문제별 VALID_EXTRA 코멘트를 바로 조회한다.
    @Test
    void 코멘트는_면접의_문제를_함께_갖고_평가_전에는_판정이_없다() {
        CodeReviewInterview codeReviewInterview = CodeReviewInterviewFixtureBuilder.builder().build();

        CodeReviewComment comment = new CodeReviewComment(codeReviewInterview, 1, 23, 23, "트랜잭션이 없어요.");

        assertAll(
                () -> assertThat(comment.getProblem()).isSameAs(codeReviewInterview.getProblem()),
                () -> assertThat(comment.getCommentNo()).isEqualTo(1),
                () -> assertThat(comment.isEvaluated()).isFalse(),
                () -> assertThat(comment.getVerdict()).isNull(),
                () -> assertThat(comment.getReason()).isNull(),
                () -> assertThat(comment.getMatchedPointNos()).isNull()
        );
    }

    @Test
    void 판정을_기록하고_이유는_500자로_자른다() {
        CodeReviewComment comment = new CodeReviewComment(CodeReviewInterviewFixtureBuilder.builder().build(), 2, 41,
                45, "쿠폰 소유자를 확인하지 않아요.");

        comment.evaluate(CodeReviewCommentVerdict.MATCHED, List.of(3), "가".repeat(600));

        assertAll(
                () -> assertThat(comment.isEvaluated()).isTrue(),
                () -> assertThat(comment.getVerdict()).isEqualTo(CodeReviewCommentVerdict.MATCHED),
                () -> assertThat(comment.getMatchedPointNos()).containsExactly(3),
                () -> assertThat(comment.getReason()).hasSize(500)
        );
    }
}
