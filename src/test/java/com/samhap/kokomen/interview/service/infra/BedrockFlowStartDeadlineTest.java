package com.samhap.kokomen.interview.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.config.AsyncConfig;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * 시작 마감은 제출과 시작이 같은 JVM이라 단조 시계로 잰다. 벽시계는 NTP 보정으로 앞뒤로 건너뛸 수 있어, 바로 시작한 작업을 마감 초과로 보거나
 * 마감을 넘겨 기다린 작업을 들여보낼 수 있다. 벽시계와 단조 시계를 따로 움직이는 시계로 둘 중 무엇을 읽는지 가른다.
 */
class BedrockFlowStartDeadlineTest {

    private static final Duration DEADLINE = AsyncConfig.BEDROCK_FLOW_START_DEADLINE;

    private final SteppingClock clock = new SteppingClock();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final BedrockFlowStartDeadline startDeadline = new BedrockFlowStartDeadline(meterRegistry,
            BedrockFlowStartDeadline.SYSTEM_DESIGN_FLOW);

    @Test
    void 벽시계가_앞으로_건너뛰어도_큐에서_기다린_시간은_늘지_않는다() {
        // given
        long submittedAt = startDeadline.submittedAt();

        // when
        clock.stepWall(Duration.ofHours(1));
        Duration waited = startDeadline.recordStart(submittedAt);

        // then
        assertAll(
                () -> assertThat(waited).isZero(),
                () -> assertThat(startDeadline.isExpired(waited)).isFalse(),
                () -> assertThat(deadlineExpiredCount()).isZero(),
                () -> assertThat(queueWaitCount()).isOne()
        );
    }

    @Test
    void 벽시계가_뒤로_건너뛰어도_마감을_넘겨_기다린_작업은_마감_초과다() {
        // given
        long submittedAt = startDeadline.submittedAt();

        // when
        clock.stepWall(Duration.ofHours(-1));
        clock.elapse(DEADLINE.plusMillis(1));
        Duration waited = startDeadline.recordStart(submittedAt);

        // then
        assertAll(
                () -> assertThat(waited).isEqualTo(DEADLINE.plusMillis(1)),
                () -> assertThat(startDeadline.isExpired(waited)).isTrue(),
                () -> assertThat(deadlineExpiredCount()).isOne(),
                () -> assertThat(queueWaitCount()).isOne(),
                () -> assertThat(meterRegistry.get(BedrockFlowStartDeadline.QUEUE_WAIT_METRIC).timer()
                        .totalTime(TimeUnit.MILLISECONDS)).isEqualTo(DEADLINE.plusMillis(1).toMillis())
        );
    }

    private double deadlineExpiredCount() {
        return meterRegistry.get(BedrockFlowStartDeadline.DEADLINE_EXPIRED_METRIC).counter().count();
    }

    private long queueWaitCount() {
        return meterRegistry.get(BedrockFlowStartDeadline.QUEUE_WAIT_METRIC).timer().count();
    }

    /**
     * 벽시계(wallTime)와 단조 시계(monotonicTime)를 따로 움직인다. {@link #stepWall}은 벽시계만 건너뛰게 하고(NTP 보정),
     * {@link #elapse}는 시간이 흐른 것이라 둘 다 움직인다. 두 시계의 시작 값을 다르게 둬 한쪽을 다른 쪽으로 읽으면 값이 어긋난다.
     */
    private static class SteppingClock implements Clock {

        private long wallMillis = Instant.parse("2026-12-26T00:00:00Z").toEpochMilli();
        private long monotonicNanos = TimeUnit.SECONDS.toNanos(42);

        void stepWall(Duration step) {
            wallMillis += step.toMillis();
        }

        void elapse(Duration duration) {
            wallMillis += duration.toMillis();
            monotonicNanos += duration.toNanos();
        }

        @Override
        public long wallTime() {
            return wallMillis;
        }

        @Override
        public long monotonicTime() {
            return monotonicNanos;
        }
    }
}
