package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import java.util.List;
import org.junit.jupiter.api.Test;

class CodeReviewProblemTest {

    // 줄 수는 프론트와 같이 JS code.split("\n")의 길이다. 끝의 빈 줄도 센다.
    @Test
    void 줄_수는_JS_split과_같게_끝의_빈_줄까지_센다() {
        assertAll(
                () -> assertThat(problemWithCode(CodeReviewSeedProblem.SOURCE_CODE).lineCount()).isEqualTo(63),
                () -> assertThat(problemWithCode("a\nb").lineCount()).isEqualTo(2),
                () -> assertThat(problemWithCode("a\n").lineCount()).isEqualTo(2),
                () -> assertThat(problemWithCode("\n").lineCount()).isEqualTo(2),
                () -> assertThat(problemWithCode("a").lineCount()).isEqualTo(1)
        );
    }

    @Test
    void 핵심_포인트가_2에서_4개이고_번호가_1부터_이어지며_줄이_코드_안이면_출제할_수_있다() {
        CodeReviewProblem problem = problemWithCode(CodeReviewSeedProblem.SOURCE_CODE);

        assertAll(
                () -> assertThat(problem.isPlayableWith(seedPoints(problem))).isTrue(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, null, null)))).isTrue(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 63), point(problem, 2, 63, 63),
                        point(problem, 3, 2, 3), point(problem, 4, 4, 5)))).isTrue()
        );
    }

    @Test
    void 핵심_포인트_수나_번호나_줄이_어긋나면_출제할_수_없다() {
        CodeReviewProblem problem = problemWithCode(CodeReviewSeedProblem.SOURCE_CODE);

        assertAll(
                () -> assertThat(problem.isPlayableWith(List.of(point(problem, 1, 1, 1)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, 1, 1), point(problem, 3, 1, 1),
                        point(problem, 4, 1, 1), point(problem, 5, 1, 1)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 3, 1, 1)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 2, 1, 1), point(problem, 1, 1, 1)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, 60, 64)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, 0, 3)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, 5, 4)))).isFalse(),
                () -> assertThat(problem.isPlayableWith(List.of(
                        point(problem, 1, 1, 1), point(problem, 2, 5, null)))).isFalse()
        );
    }

    private static CodeReviewProblem problemWithCode(String sourceCode) {
        return CodeReviewProblemFixtureBuilder.builder().sourceCode(sourceCode).build();
    }

    private static List<CodeReviewCorePoint> seedPoints(CodeReviewProblem problem) {
        return CodeReviewSeedProblem.CORE_POINTS.stream()
                .map(point -> new CodeReviewCorePoint(problem, point.pointNo(), point.kind(), point.description(),
                        point.startLine(), point.endLine()))
                .toList();
    }

    private static CodeReviewCorePoint point(CodeReviewProblem problem, int pointNo, Integer startLine,
                                             Integer endLine) {
        return new CodeReviewCorePoint(problem, pointNo, CodeReviewCorePointKind.BUG, "핵심 포인트 " + pointNo,
                startLine, endLine);
    }
}
