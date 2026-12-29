package com.samhap.kokomen.interview.domain;

import static com.samhap.kokomen.answer.domain.AnswerRank.A;
import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.C;
import static com.samhap.kokomen.answer.domain.AnswerRank.F;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.util.List;
import org.junit.jupiter.api.Test;

class InterviewReportScoreTest {

    // 손으로 계산한 값. 반올림 경계(x.5)는 올린다.
    @Test
    void 충족률과_등급_평균을_반씩_더해_정수로_반올림한다() {
        assertAll(
                // 50 + 0 = 50
                () -> assertThat(InterviewReportScore.calculate(1, 1, List.of(F))).isEqualTo(50),
                // 25 + 37.5 = 62.5 → 63
                () -> assertThat(InterviewReportScore.calculate(1, 2, List.of(B))).isEqualTo(63),
                // 등급 평균 4.5 / 6 = 0.75 → 16.67 + 37.5 = 54.17
                () -> assertThat(InterviewReportScore.calculate(1, 3, List.of(A, B, C, A, B, C))).isEqualTo(54),
                () -> assertThat(InterviewReportScore.calculate(0, 5, List.of(F, F))).isZero(),
                () -> assertThat(InterviewReportScore.calculate(5, 5, List.of(A, A))).isEqualTo(100)
        );
    }

    @Test
    void 평가_포인트가_없거나_충족_수가_범위_밖이거나_등급이_없으면_계산하지_않는다() {
        assertAll(
                () -> assertThatThrownBy(() -> InterviewReportScore.calculate(0, 0, List.of(A)))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> InterviewReportScore.calculate(2, 1, List.of(A)))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> InterviewReportScore.calculate(-1, 1, List.of(A)))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> InterviewReportScore.calculate(1, 1, List.of()))
                        .isInstanceOf(IllegalArgumentException.class)
        );
    }
}
