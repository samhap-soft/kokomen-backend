package com.samhap.kokomen.interview.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.external.CodeReviewLlmMetrics.Outcome;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerSignals.Signal;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 코드 리뷰 LLM 지표는 카디널리티를 묶으려고 태그 키를 call_type, outcome, rank, signal로 한정하고 값도 그 enum 이름만 쓴다. 면접 id·회원
 * id·문제 id·코멘트 수는 태그로 쓰지 않는다(로그에 남긴다).
 */
class CodeReviewLlmMetricsTest {

    private static final Set<String> METER_NAMES = Set.of("code_review_llm_call", "code_review_llm_output_ratio",
            "code_review_answer_rank", "code_review_answer_signal", "code_review_question_flag");
    private static final Set<String> TAG_KEYS = Set.of("call_type", "outcome", "rank", "signal");
    private static final String HISTOGRAM_SUFFIX = ".histogram";
    private static final String BUCKET_TAG_KEY = "le";

    @Test
    void LLM_미터의_태그는_정해진_키와_enum_이름뿐이다() {
        // given
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CodeReviewLlmMetrics metrics = new CodeReviewLlmMetrics(registry);
        Set<String> enumNames = Stream.of(CodeReviewCallType.values(), Outcome.values(), AnswerRank.values(),
                        Signal.values())
                .flatMap(Arrays::stream)
                .map(Enum::name)
                .collect(Collectors.toSet());

        // when
        for (CodeReviewCallType callType : CodeReviewCallType.values()) {
            for (Outcome outcome : Outcome.values()) {
                metrics.recordCall(callType, outcome, Duration.ofSeconds(1));
            }
            metrics.recordOutputRatio(callType, 0.5);
            metrics.countQuestionFlag(callType);
            for (AnswerRank rank : AnswerRank.values()) {
                metrics.countAnswerRank(callType, rank);
            }
            for (Signal signal : Signal.values()) {
                metrics.countAnswerSignal(callType, signal);
            }
        }

        // then
        // SLO 버킷은 같은 이름에 .histogram을 붙인 게이지와 경계 태그(le)로 따로 잡힌다(Prometheus의 _bucket). 경계는 정한 값이다.
        assertAll(
                () -> assertThat(registry.getMeters())
                        .extracting(meter -> meter.getId().getName().replace(HISTOGRAM_SUFFIX, ""))
                        .containsOnly(METER_NAMES.toArray(String[]::new)),
                () -> assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(tagsOf(meter))
                        .filteredOn(tag -> !BUCKET_TAG_KEY.equals(tag.getKey()))
                        .allSatisfy(tag -> {
                            assertThat(tag.getKey()).isIn(TAG_KEYS);
                            assertThat(tag.getValue()).isIn(enumNames);
                        }))
        );
    }

    // 알림 규칙(30초 버킷 초과, 출력 0.9 초과)이 버킷 경계에 기대므로 경계를 고정한다.
    @Test
    void 호출_시간과_출력_비율은_정한_구간으로_센다() {
        // given
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CodeReviewLlmMetrics metrics = new CodeReviewLlmMetrics(registry);

        // when
        metrics.recordCall(CodeReviewCallType.REVIEW, Outcome.SUCCESS, Duration.ofMillis(20_400));
        metrics.recordOutputRatio(CodeReviewCallType.REVIEW, 0.8);

        // then
        CountAtBucket[] callBuckets = registry.get("code_review_llm_call").tag("call_type", "REVIEW")
                .tag("outcome", "SUCCESS").timer().takeSnapshot().histogramCounts();
        CountAtBucket[] ratioBuckets = registry.get("code_review_llm_output_ratio").tag("call_type", "REVIEW")
                .summary().takeSnapshot().histogramCounts();
        assertAll(
                () -> assertThat(callBuckets).extracting(bucket -> bucket.bucket(TimeUnit.SECONDS))
                        .containsExactly(10.0, 20.0, 30.0, 60.0, 85.0),
                () -> assertThat(callBuckets).extracting(CountAtBucket::count)
                        .containsExactly(0.0, 0.0, 1.0, 1.0, 1.0),
                () -> assertThat(ratioBuckets).extracting(CountAtBucket::bucket)
                        .containsExactly(0.5, 0.8, 0.9, 1.0)
        );
    }

    private static Iterable<Tag> tagsOf(Meter meter) {
        return meter.getId().getTags();
    }
}
