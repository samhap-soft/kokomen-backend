package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.domain.InterviewReportScore;
import java.util.List;

/**
 * 리포트 점수(total_score, 0~100). LLM이 매기지 않고 서버가 리뷰의 핵심 포인트 발견 수와 등급 4개(리뷰 + 꼬리질문 3개)로 계산한다.
 * 공식은 시스템 설계와 같은 {@link InterviewReportScore}이고, 충족률 자리에 핵심 포인트 발견률을 쓴다. 랭킹에 더하는 등급 점수 합
 * (interview.total_score)과는 다른 값이다.
 */
public final class CodeReviewReportScore {

    private CodeReviewReportScore() {
    }

    /**
     * @param foundCount     리뷰가 찾은 핵심 포인트 수
     * @param corePointCount 문제의 핵심 포인트 수
     * @param ranks          리뷰 등급과 꼬리질문 답변 등급 3개, 모두 {@value CodeReviewInterview#MAX_QUESTION_COUNT}개
     */
    public static int calculate(int foundCount, int corePointCount, List<AnswerRank> ranks) {
        if (ranks.size() != CodeReviewInterview.MAX_QUESTION_COUNT) {
            throw new IllegalArgumentException("답변 등급은 %d개여야 합니다: %d개".formatted(
                    CodeReviewInterview.MAX_QUESTION_COUNT, ranks.size()));
        }
        return InterviewReportScore.calculate(foundCount, corePointCount, ranks);
    }
}
