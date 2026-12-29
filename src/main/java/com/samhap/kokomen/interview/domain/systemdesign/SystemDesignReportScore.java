package com.samhap.kokomen.interview.domain.systemdesign;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.InterviewReportScore;
import java.util.List;

/**
 * 리포트 점수(0~100). LLM이 매기지 않고 서버가 마지막 답변 채점의 평가 포인트 판정과 답변 등급으로 계산한다.
 * 랭킹에 더하는 등급 점수 합(interview.total_score)과는 다른 값이다.
 */
public final class SystemDesignReportScore {

    private SystemDesignReportScore() {
    }

    /**
     * {@code round(100 × (0.5 × 충족률 + 0.5 × 등급 평균))}. 충족률은 충족한 평가 포인트 수 / 평가 포인트 수, 등급 평균은 답변마다
     * A 1.0, B 0.75, C 0.5, D 0.25, F 0으로 바꾼 값의 평균이다. 공식은 코드 리뷰 면접과 같은 {@link InterviewReportScore}다.
     *
     * @param metCount   충족한 평가 포인트 수
     * @param pointCount 문제의 평가 포인트 수(1 이상)
     * @param ranks      질문마다 하나씩 {@value SystemDesignInterview#MAX_QUESTION_COUNT}개의 답변 등급
     */
    public static int calculate(int metCount, int pointCount, List<AnswerRank> ranks) {
        if (ranks.size() != SystemDesignInterview.MAX_QUESTION_COUNT) {
            throw new IllegalArgumentException("답변 등급은 %d개여야 합니다: %d개".formatted(
                    SystemDesignInterview.MAX_QUESTION_COUNT, ranks.size()));
        }
        return InterviewReportScore.calculate(metCount, pointCount, ranks);
    }
}
