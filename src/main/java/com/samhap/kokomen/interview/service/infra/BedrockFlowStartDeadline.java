package com.samhap.kokomen.interview.service.infra;

import com.samhap.kokomen.global.config.AsyncConfig;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;

/**
 * Bedrock 실행기(bedrockFlowCallbackExecutor) 작업 하나의 시작 마감과 지표. 제출하는 스레드가 {@link #submittedAt}으로 제출 시각을 잡고,
 * 워커가 LLM을 부르기 전에 {@link #recordStart}로 큐에서 기다린 시간을 잰 뒤 {@link #isExpired}로 마감을 넘겼는지 본다. 넘겼으면 그
 * 흐름의 실패 경로로 끝내고 LLM을 부르지 않는다. 마감은 {@link AsyncConfig#BEDROCK_FLOW_START_DEADLINE}이고 기다린 시간이 마감보다 길 때만
 * 넘긴 것이다.
 *
 * <p>시간은 지표 레지스트리 Clock의 단조 시계(monotonicTime, 운영은 System.nanoTime)로 잰다. 제출과 시작이 같은 JVM이라 단조 시계로 잴 수
 * 있고, 벽시계는 NTP 보정으로 앞뒤로 건너뛰어 바로 시작한 작업을 마감 초과로 보거나 마감을 넘긴 작업을 들여보낼 수 있다. 테스트는 MockClock을
 * 쓰는 레지스트리로 시간을 정한다.
 *
 * <p>지표는 흐름 태그(flow) 하나만 붙인다: 큐 대기 Timer({@value #QUEUE_WAIT_METRIC}), 마감 초과
 * Counter({@value #DEADLINE_EXPIRED_METRIC}), 제출 거절 Counter({@value #REJECTED_METRIC}). 면접 id·회원 id는 태그로 쓰지 않는다.
 */
public class BedrockFlowStartDeadline {

    public static final String QUEUE_WAIT_METRIC = "bedrock_flow_queue_wait";
    public static final String DEADLINE_EXPIRED_METRIC = "bedrock_flow_deadline_expired";
    public static final String REJECTED_METRIC = "bedrock_flow_rejected";
    public static final String FLOW_TAG = "flow";
    public static final String INTERVIEW_FLOW = "interview";
    public static final String ANSWER_FEEDBACK_FLOW = "answer-feedback";
    public static final String SYSTEM_DESIGN_FLOW = "system-design";
    public static final String CODE_REVIEW_FLOW = "code-review";

    private final Clock clock;
    private final String flow;
    private final Timer queueWait;
    private final Counter deadlineExpired;
    private final Counter rejected;

    public BedrockFlowStartDeadline(MeterRegistry meterRegistry, String flow) {
        this.clock = meterRegistry.config().clock();
        this.flow = flow;
        this.queueWait = Timer.builder(QUEUE_WAIT_METRIC)
                .description("Bedrock 실행기 작업이 제출부터 워커 시작까지 큐에서 기다린 시간")
                .tag(FLOW_TAG, flow)
                .register(meterRegistry);
        this.deadlineExpired = Counter.builder(DEADLINE_EXPIRED_METRIC)
                .description("시작 마감을 넘겨 LLM 없이 끝낸 Bedrock 실행기 작업 수")
                .tag(FLOW_TAG, flow)
                .register(meterRegistry);
        this.rejected = Counter.builder(REJECTED_METRIC)
                .description("큐가 가득 차 Bedrock 실행기가 받지 않은 작업 수")
                .tag(FLOW_TAG, flow)
                .register(meterRegistry);
    }

    public String flow() {
        return flow;
    }

    /**
     * 제출하는 스레드가 execute 바로 앞에서 부른다. 단조 시계의 나노초라 같은 JVM의 {@link #recordStart}에만 넘긴다.
     */
    public long submittedAt() {
        return clock.monotonicTime();
    }

    /**
     * 워커가 작업을 시작할 때 부른다. 제출부터 지금까지 기다린 시간을 큐 대기 Timer에 남기고 돌려준다.
     *
     * @param submittedNanos {@link #submittedAt}이 돌려준 값
     */
    public Duration recordStart(long submittedNanos) {
        Duration waited = Duration.ofNanos(clock.monotonicTime() - submittedNanos);
        queueWait.record(waited);
        return waited;
    }

    /**
     * 기다린 시간이 시작 마감보다 길면 마감 초과 Counter를 올리고 true다. 정확히 마감이면 마감 안이다.
     */
    public boolean isExpired(Duration waited) {
        if (waited.compareTo(AsyncConfig.BEDROCK_FLOW_START_DEADLINE) <= 0) {
            return false;
        }
        deadlineExpired.increment();
        return true;
    }

    public void recordRejected() {
        rejected.increment();
    }
}
