package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.answer.domain.AnswerRank;

/**
 * 리뷰 등급. LLM은 판정만 하고 등급은 서버가 이 규칙으로 계산해, 같은 판정이면 항상 같은 등급이 나온다(기획안 4절, 목의 v 함수).
 * 위에서부터 처음 맞는 조건의 기본 등급을 주고, VALID_EXTRA가 {@value #BONUS_VALID_EXTRA_COUNT}개 이상이면 한 단계 올린다(A 상한).
 * MINOR와 INVALID는 등급을 바꾸지 않는다.
 *
 * <ol>
 *     <li>핵심 포인트를 하나도 찾지 못했고 VALID_EXTRA도 없음: F</li>
 *     <li>핵심 포인트를 하나도 찾지 못함: D</li>
 *     <li>핵심 포인트를 모두 찾음: A</li>
 *     <li>1개 놓침: B, 2개 놓침: C, 3개 이상 놓침: D</li>
 * </ol>
 */
public final class CodeReviewGrade {

    public static final int BONUS_VALID_EXTRA_COUNT = 2;

    private CodeReviewGrade() {
    }

    public static AnswerRank calculate(int coreTotalCount, int coreFoundCount, int validExtraCount) {
        validate(coreTotalCount, coreFoundCount, validExtraCount);
        AnswerRank baseRank = baseRank(coreTotalCount, coreFoundCount, validExtraCount);
        if (validExtraCount >= BONUS_VALID_EXTRA_COUNT) {
            return oneStepUp(baseRank);
        }
        return baseRank;
    }

    private static AnswerRank baseRank(int coreTotalCount, int coreFoundCount, int validExtraCount) {
        if (coreFoundCount == 0) {
            return validExtraCount == 0 ? AnswerRank.F : AnswerRank.D;
        }
        return switch (coreTotalCount - coreFoundCount) {
            case 0 -> AnswerRank.A;
            case 1 -> AnswerRank.B;
            case 2 -> AnswerRank.C;
            default -> AnswerRank.D;
        };
    }

    private static AnswerRank oneStepUp(AnswerRank rank) {
        return switch (rank) {
            case A, B -> AnswerRank.A;
            case C -> AnswerRank.B;
            case D -> AnswerRank.C;
            case F -> AnswerRank.D;
        };
    }

    private static void validate(int coreTotalCount, int coreFoundCount, int validExtraCount) {
        if (coreTotalCount < 1) {
            throw new IllegalArgumentException("핵심 포인트는 1개 이상이어야 합니다: %d".formatted(coreTotalCount));
        }
        if (coreFoundCount < 0 || coreFoundCount > coreTotalCount) {
            throw new IllegalArgumentException(
                    "찾은 핵심 포인트 수는 0~%d이어야 합니다: %d".formatted(coreTotalCount, coreFoundCount));
        }
        if (validExtraCount < 0) {
            throw new IllegalArgumentException("유효한 추가 지적 수는 0 이상이어야 합니다: %d".formatted(validExtraCount));
        }
    }
}
