package com.samhap.kokomen.interview.external;

import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;

/**
 * 코드 리뷰 면접 LLM 호출의 사용량·실패 로그. 면접 단위로 토큰 사용량을 남겨 비용과 잘림을 추적한다.
 * {@code @ExecutionTimer}는 예외가 나면 시간을 남기지 않아 실패 로그에 걸린 시간을 함께 적는다.
 *
 * <p>사용량 로그는 앞의 키(interviewId~stopReason)와 순서를 그대로 두고 뒤에 걸린 시간(elapsedMillis, 서버가 잰 monotonic 시간),
 * Bedrock이 잰 시간(bedrockLatencyMs), 출력 상한(maxTokens)과 그 비율(outputTokenPercent), 문제 id를 덧붙인다. 리뷰 평가는 코멘트 수,
 * 꼬리질문 채점은 질문 순번을 더한다. 30코멘트 리뷰가 폴링(30초)에 얼마나 가까운지와 잘림에 얼마나 가까운지를 운영에서 본다.
 */
@Slf4j
public final class CodeReviewBedrockCallLogger {

    // 리뷰 평가와 1·2번째 답변은 30초 폴링, 마지막 답변은 90초 폴링이다. 그보다 조금 앞에서 WARN을 남긴다.
    private static final long SLOW_CALL_MILLIS = 25_000;
    private static final long SLOW_END_CALL_MILLIS = 60_000;
    private static final int NEAR_LIMIT_OUTPUT_PERCENT = 90;

    private CodeReviewBedrockCallLogger() {
    }

    /**
     * 응답에 usage나 metrics가 없어도 실패하지 않고 빈 값(null)으로 적는다. 오래 걸렸거나(리뷰·답변 25초, 마지막 답변 60초 이상) 출력이
     * 상한의 90% 이상이면 WARN 한 줄을 더 남긴다.
     */
    public static void logUsage(CodeReviewCallType callType, Long interviewId, ConverseResponse response,
                                UsageDetails details) {
        TokenUsage usage = response.usage();
        Integer outputTokens = usage == null ? null : usage.outputTokens();
        Integer outputTokenPercent = outputTokens == null || details.maxTokens() <= 0
                ? null : (int) (outputTokens * 100L / details.maxTokens());
        Long bedrockLatencyMs = response.metrics() == null ? null : response.metrics().latencyMs();
        log.info("코드 리뷰 LLM 사용량 - interviewId: {}, callType: {}, inputTokens: {}, outputTokens: {}, "
                        + "cacheReadInputTokens: {}, cacheWriteInputTokens: {}, stopReason: {}, elapsedMillis: {}, "
                        + "bedrockLatencyMs: {}, maxTokens: {}, outputTokenPercent: {}, problemId: {}, {}: {}",
                interviewId, callType,
                usage == null ? null : usage.inputTokens(),
                outputTokens,
                usage == null ? null : usage.cacheReadInputTokens(),
                usage == null ? null : usage.cacheWriteInputTokens(),
                response.stopReasonAsString(),
                details.elapsedMillis(), bedrockLatencyMs, details.maxTokens(), outputTokenPercent,
                details.problemId(), details.stepName(), details.stepValue());
        boolean slow = details.elapsedMillis() >= slowCallMillis(callType);
        boolean nearLimit = outputTokenPercent != null && outputTokenPercent >= NEAR_LIMIT_OUTPUT_PERCENT;
        if (slow || nearLimit) {
            log.warn("코드 리뷰 LLM 호출이 느리거나 출력이 상한에 가깝습니다 - interviewId: {}, callType: {}, elapsedMillis: {}, "
                            + "outputTokens: {}, maxTokens: {}, outputTokenPercent: {}", interviewId, callType,
                    details.elapsedMillis(), outputTokens, details.maxTokens(), outputTokenPercent);
        }
    }

    public static void logFailure(CodeReviewCallType callType, Long interviewId, long elapsedMillis,
                                  Exception exception) {
        log.warn("코드 리뷰 LLM 호출 실패 - interviewId: {}, callType: {}, elapsedMillis: {}", interviewId, callType,
                elapsedMillis, exception);
    }

    private static long slowCallMillis(CodeReviewCallType callType) {
        return callType == CodeReviewCallType.END ? SLOW_END_CALL_MILLIS : SLOW_CALL_MILLIS;
    }

    /**
     * @param elapsedMillis converse를 부르기 전부터 응답을 받을 때까지(서버가 잰 monotonic 시간)
     * @param stepName      리뷰 평가는 commentCount, 꼬리질문 채점은 questionOrder
     * @param stepValue     코멘트 수나 이번 꼬리질문 순번
     */
    public record UsageDetails(
            long elapsedMillis,
            int maxTokens,
            Long problemId,
            String stepName,
            int stepValue
    ) {
    }
}
