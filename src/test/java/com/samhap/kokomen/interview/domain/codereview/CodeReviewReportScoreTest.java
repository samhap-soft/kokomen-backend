package com.samhap.kokomen.interview.domain.codereview;

import static com.samhap.kokomen.answer.domain.AnswerRank.A;
import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.C;
import static com.samhap.kokomen.answer.domain.AnswerRank.D;
import static com.samhap.kokomen.answer.domain.AnswerRank.F;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.util.List;
import org.junit.jupiter.api.Test;

class CodeReviewReportScoreTest {

    // round(100 × (0.5 × 발견 수/핵심 포인트 수 + 0.5 × 등급 평균)), 등급 A 1.0·B 0.75·C 0.5·D 0.25·F 0을 손으로 계산한 값이다.
    @Test
    void 리포트_점수는_발견률과_등급_평균을_반씩_더해_반올림한다() {
        assertAll(
                () -> assertThat(CodeReviewReportScore.calculate(3, 3, List.of(A, A, A, A))).isEqualTo(100),
                () -> assertThat(CodeReviewReportScore.calculate(0, 3, List.of(F, F, F, F))).isZero(),
                // 33.33 + 50 = 83.33
                () -> assertThat(CodeReviewReportScore.calculate(2, 3, List.of(A, A, A, A))).isEqualTo(83),
                // 25 + 37.5 = 62.5 → 63
                () -> assertThat(CodeReviewReportScore.calculate(1, 2, List.of(B, B, B, B))).isEqualTo(63),
                // 0 + 31.25
                () -> assertThat(CodeReviewReportScore.calculate(0, 3, List.of(A, B, C, D))).isEqualTo(31),
                // 33.33 + 18.75 = 52.08
                () -> assertThat(CodeReviewReportScore.calculate(2, 3, List.of(B, C, D, F))).isEqualTo(52),
                // 12.5 + 25 = 37.5 → 38
                () -> assertThat(CodeReviewReportScore.calculate(1, 4, List.of(C, C, C, C))).isEqualTo(38)
        );
    }

    @Test
    void 등급은_리뷰와_꼬리질문_3개를_합친_4개여야_한다() {
        assertAll(
                () -> assertThatThrownBy(() -> CodeReviewReportScore.calculate(1, 3, List.of(A, A, A)))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> CodeReviewReportScore.calculate(1, 3, List.of(A, A, A, A, A)))
                        .isInstanceOf(IllegalArgumentException.class)
        );
    }

    @Test
    void 발견_수가_핵심_포인트_수를_넘으면_계산하지_않는다() {
        assertThatThrownBy(() -> CodeReviewReportScore.calculate(4, 3, List.of(A, A, A, A)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
