package com.samhap.kokomen.interview.external;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerSignals.Signal;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * 코드 리뷰 면접 LLM 호출의 Micrometer 지표. 태그 키는 call_type, outcome, rank, signal뿐이고 값은 그 enum 이름이다. 면접 id·회원 id·문제
 * id·코멘트 수는 카디널리티 때문에 태그로 쓰지 않고 사용량 로그에 남긴다.
 *
 * <ul>
 *     <li>{@value #CALL_METRIC}(Timer, call_type·outcome): converse부터 응답 검증까지 걸린 시간. SLO 10·20·30·60·85초(30초는 리뷰·
 *     1·2번째 답변 폴링, 85초는 호출 상한)</li>
 *     <li>{@value #OUTPUT_PERCENT_METRIC}(DistributionSummary, call_type): 출력 토큰 × 100 / maxTokens(백분율). 사용량 로그의
 *     outputTokenPercent는 정수로 버린 값이고 이 지표는 버리지 않은 값이다(3,277/4,096은 로그 80, 지표 80.0049라 80 초과 구간).
 *     SLO 50·80·90·100(100이면 잘림). 경계는 정수여야 한다(OUTPUT_PERCENT_SLOS 주석)</li>
 *     <li>{@value #ANSWER_RANK_METRIC}(Counter, call_type·rank): 꼬리질문 답변 등급 분포</li>
 *     <li>{@value #ANSWER_SIGNAL_METRIC}(Counter, call_type·signal): 답변의 채점 조작 신호</li>
 *     <li>{@value #QUESTION_FLAG_METRIC}(Counter, call_type): 놓친 핵심 포인트가 있을 때 금지 낱말이 든 꼬리질문</li>
 * </ul>
 *
 * <p>걸린 시간은 이 레지스트리의 Clock(monotonic)으로 잰다. 테스트는 MockClock을 쓰는 레지스트리로 시간을 정한다.
 */
@Component
public class CodeReviewLlmMetrics {

    public static final String CALL_METRIC = "code_review_llm_call";
    public static final String OUTPUT_PERCENT_METRIC = "code_review_llm_output_percent";
    public static final String ANSWER_RANK_METRIC = "code_review_answer_rank";
    public static final String ANSWER_SIGNAL_METRIC = "code_review_answer_signal";
    public static final String QUESTION_FLAG_METRIC = "code_review_question_flag";

    private static final String CALL_TYPE_TAG = "call_type";
    private static final Duration[] CALL_SLOS = {Duration.ofSeconds(10), Duration.ofSeconds(20),
            Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(85)};
    // Micrometer의 고정 경계 히스토그램(Prometheus 레지스트리도 같다)은 double 값을 올림한 정수로 버킷을 고른다. 그래서 0~1 비율에 소수
    // 경계를 두면 1 이하 값이 모두 1.0 버킷에 든다. 백분율을 정수 경계로 센다(정수 경계 b에서는 v ≤ b와 올림한 v ≤ b가 같다). 비율로
    // 되돌리거나 소수 경계를 더하지 않는다.
    private static final double[] OUTPUT_PERCENT_SLOS = {50, 80, 90, 100};

    private final MeterRegistry meterRegistry;

    public CodeReviewLlmMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public Clock clock() {
        return meterRegistry.config().clock();
    }

    public void recordCall(CodeReviewCallType callType, Outcome outcome, Duration elapsed) {
        Timer.builder(CALL_METRIC)
                .description("코드 리뷰 LLM 호출(converse부터 응답 검증까지) 시간")
                .tag(CALL_TYPE_TAG, callType.name())
                .tag("outcome", outcome.name())
                .serviceLevelObjectives(CALL_SLOS)
                .register(meterRegistry)
                .record(elapsed);
    }

    public void recordOutputPercent(CodeReviewCallType callType, double outputPercent) {
        DistributionSummary.builder(OUTPUT_PERCENT_METRIC)
                .description("코드 리뷰 LLM 출력 토큰 × 100 / maxTokens")
                .tag(CALL_TYPE_TAG, callType.name())
                .serviceLevelObjectives(OUTPUT_PERCENT_SLOS)
                .register(meterRegistry)
                .record(outputPercent);
    }

    public void countAnswerRank(CodeReviewCallType callType, AnswerRank rank) {
        Counter.builder(ANSWER_RANK_METRIC)
                .description("코드 리뷰 꼬리질문 답변 등급")
                .tag(CALL_TYPE_TAG, callType.name())
                .tag("rank", rank.name())
                .register(meterRegistry)
                .increment();
    }

    public void countAnswerSignal(CodeReviewCallType callType, Signal signal) {
        Counter.builder(ANSWER_SIGNAL_METRIC)
                .description("코드 리뷰 꼬리질문 답변의 채점 조작 신호")
                .tag(CALL_TYPE_TAG, callType.name())
                .tag("signal", signal.name())
                .register(meterRegistry)
                .increment();
    }

    public void countQuestionFlag(CodeReviewCallType callType) {
        Counter.builder(QUESTION_FLAG_METRIC)
                .description("놓친 핵심 포인트가 있을 때 금지 낱말이 든 코드 리뷰 꼬리질문")
                .tag(CALL_TYPE_TAG, callType.name())
                .register(meterRegistry)
                .increment();
    }

    public enum Outcome {
        SUCCESS,
        INVALID_OUTPUT,
        SDK_ERROR,
    }
}
