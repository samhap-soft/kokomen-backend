package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.samhap.kokomen.answer.domain.AnswerRank;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CodeReviewGradeTest {

    // 기획안 4절 표와 목의 등급 함수(v): 위에서부터 처음 맞는 조건의 기본 등급, VALID_EXTRA 2개 이상이면 한 단계 올림(A 상한).
    // 핵심 포인트 2~4개 × 발견 수 전부 × 유효한 추가 지적 0~3개.
    @ParameterizedTest(name = "핵심 {0}개 중 {1}개 발견, 유효 추가 {2}개 → {3}")
    @CsvSource({
            "2,0,0,F", "2,0,1,D", "2,0,2,C", "2,0,3,C",
            "2,1,0,B", "2,1,1,B", "2,1,2,A", "2,1,3,A",
            "2,2,0,A", "2,2,1,A", "2,2,2,A", "2,2,3,A",
            "3,0,0,F", "3,0,1,D", "3,0,2,C", "3,0,3,C",
            "3,1,0,C", "3,1,1,C", "3,1,2,B", "3,1,3,B",
            "3,2,0,B", "3,2,1,B", "3,2,2,A", "3,2,3,A",
            "3,3,0,A", "3,3,1,A", "3,3,2,A", "3,3,3,A",
            "4,0,0,F", "4,0,1,D", "4,0,2,C", "4,0,3,C",
            "4,1,0,D", "4,1,1,D", "4,1,2,C", "4,1,3,C",
            "4,2,0,C", "4,2,1,C", "4,2,2,B", "4,2,3,B",
            "4,3,0,B", "4,3,1,B", "4,3,2,A", "4,3,3,A",
            "4,4,0,A", "4,4,1,A", "4,4,2,A", "4,4,3,A",
    })
    void 리뷰_등급은_핵심_포인트_발견_수와_유효한_추가_지적_수로_정한다(int coreTotalCount, int coreFoundCount,
                                                       int validExtraCount, AnswerRank expected) {
        assertThat(CodeReviewGrade.calculate(coreTotalCount, coreFoundCount, validExtraCount)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "핵심 {0}개 중 {1}개 발견, 유효 추가 {2}개")
    @CsvSource({"0,0,0", "3,4,0", "3,-1,0", "3,1,-1"})
    void 개수가_맞지_않으면_등급을_정하지_않는다(int coreTotalCount, int coreFoundCount, int validExtraCount) {
        assertThatThrownBy(() -> CodeReviewGrade.calculate(coreTotalCount, coreFoundCount, validExtraCount))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
