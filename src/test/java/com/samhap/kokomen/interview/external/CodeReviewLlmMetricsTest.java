package com.samhap.kokomen.interview.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.interview.external.CodeReviewLlmMetrics.Outcome;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerSignals.Signal;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 코드 리뷰 LLM 지표는 카디널리티를 묶으려고 태그 키를 call_type, outcome, rank, signal로 한정하고 값도 그 enum 이름만 쓴다. 면접 id·회원
 * id·문제 id·코멘트 수는 태그로 쓰지 않는다(로그에 남긴다).
 */
class CodeReviewLlmMetricsTest {

    private static final Set<String> METER_NAMES = Set.of("code_review_llm_call", "code_review_llm_output_percent",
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
            metrics.recordOutputPercent(callType, 50.0);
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

    // 알림 규칙(30초 버킷 초과, 출력 90% 초과)이 버킷 경계에 기대므로 경계와 각 구간에 든 수를 고정한다. 운영의 Prometheus 레지스트리와
    // 테스트의 Simple 레지스트리 모두 고정 경계 히스토그램이 double 값을 올림한 정수로 구간을 고른다. 경계가 정수(백분율)라 값이 제 구간에
    // 든다: 경계와 같은 50은 50 이하, 3,277/4,096(80.0049)과 1,843/2,048(89.99)은 80 초과 90 이하, 100은 100 이하다. 누적 수다.
    @ParameterizedTest
    @MethodSource("registries")
    void 호출_시간과_출력_비율은_정한_구간에_센다(MeterRegistry registry) {
        // given
        CodeReviewLlmMetrics metrics = new CodeReviewLlmMetrics(registry);

        // when
        metrics.recordCall(CodeReviewCallType.REVIEW, Outcome.SUCCESS, Duration.ofMillis(20_400));
        metrics.recordOutputPercent(CodeReviewCallType.REVIEW, 1_024 * 100.0 / 2_048);
        metrics.recordOutputPercent(CodeReviewCallType.REVIEW, 3_277 * 100.0 / 4_096);
        metrics.recordOutputPercent(CodeReviewCallType.REVIEW, 1_843 * 100.0 / 2_048);
        metrics.recordOutputPercent(CodeReviewCallType.REVIEW, 4_096 * 100.0 / 4_096);

        // then
        CountAtBucket[] callBuckets = registry.get("code_review_llm_call").tag("call_type", "REVIEW")
                .tag("outcome", "SUCCESS").timer().takeSnapshot().histogramCounts();
        CountAtBucket[] percentBuckets = registry.get("code_review_llm_output_percent").tag("call_type", "REVIEW")
                .summary().takeSnapshot().histogramCounts();
        assertAll(
                () -> assertThat(callBuckets).extracting(bucket -> bucket.bucket(TimeUnit.SECONDS))
                        .containsExactly(10.0, 20.0, 30.0, 60.0, 85.0),
                () -> assertThat(callBuckets).extracting(CountAtBucket::count)
                        .containsExactly(0.0, 0.0, 1.0, 1.0, 1.0),
                () -> assertThat(percentBuckets).extracting(CountAtBucket::bucket)
                        .containsExactly(50.0, 80.0, 90.0, 100.0),
                () -> assertThat(percentBuckets).extracting(CountAtBucket::count)
                        .containsExactly(1.0, 1.0, 3.0, 4.0)
        );
    }

    // 운영 알림은 Prometheus가 긁어 간 버킷 줄로 센다. 출력 90% 초과 = _count − _bucket{le="90.0"}이다. PromQL로 뺄 때는 _bucket에만 le
    // 레이블이 있으므로 sum by (call_type)이나 ignoring(le)로 레이블을 맞춘다.
    @Test
    void 출력_비율은_Prometheus_버킷_줄에서도_값이_든_구간에_있다() {
        // given
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        CodeReviewLlmMetrics metrics = new CodeReviewLlmMetrics(registry);

        // when
        metrics.recordOutputPercent(CodeReviewCallType.REVIEW, 80.0);

        // then
        assertThat(registry.scrape()).contains(
                "code_review_llm_output_percent_bucket{call_type=\"REVIEW\",le=\"50.0\"} 0",
                "code_review_llm_output_percent_bucket{call_type=\"REVIEW\",le=\"80.0\"} 1",
                "code_review_llm_output_percent_bucket{call_type=\"REVIEW\",le=\"90.0\"} 1");
    }

    private static Stream<Named<MeterRegistry>> registries() {
        return Stream.of(
                Named.of("SimpleMeterRegistry", new SimpleMeterRegistry(SimpleConfig.DEFAULT, new MockClock())),
                Named.of("PrometheusMeterRegistry", new PrometheusMeterRegistry(PrometheusConfig.DEFAULT,
                        new PrometheusRegistry(), new MockClock())));
    }

    private static Iterable<Tag> tagsOf(Meter meter) {
        return meter.getId().getTags();
    }
}
