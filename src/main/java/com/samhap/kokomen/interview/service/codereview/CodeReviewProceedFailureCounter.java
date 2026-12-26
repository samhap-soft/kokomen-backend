package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.ProceedFailureCause;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 같은 면접·같은 단계(리뷰 0, 꼬리질문 1~3)의 평가 실패(LLM_FAILED)가 연달아 쌓이는 것을 센다(Redis). 시스템 설계의 실패 카운터와 같은
 * 규칙이다. 실패마다 1을 더하고 그 단계의 평가가 성공하면 지운다. 키는 마지막 실패부터 {@link #TTL} 뒤에 사라진다. 사용자 동작은 바꾸지
 * 않는다(다시 내는 것을 막지 않는다). {@value #REPEATED_FAILURE_THRESHOLD}번째 실패부터는 실패할 때마다 ERROR 한 줄("반복 실패")을 남겨,
 * 큰 리뷰의 평가가 잘림으로 거듭 실패하는 것처럼 면접자가 그 단계를 넘길 수 없는 상황을 운영에서 알아채게 한다. 실패마다 원인(LLM, 제출 거절,
 * 시작 마감 초과)도 따로 세어 그 줄에 함께 남긴다. 요청이 몰려 다시 낸 제출이 거절되거나 늦게 시작해 쌓인 "반복 실패"를 잘림 반복과 가르려는
 * 것이다.
 *
 * <p>운영 신호일 뿐이라 Redis 오류는 WARN만 남기고 삼킨다. 평가 상태 기록과 진행 락 해제를 막지 않는다.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class CodeReviewProceedFailureCounter {

    public static final String KEY_PREFIX = "code-review:proceed:fail-count:";
    public static final Duration TTL = Duration.ofHours(1);
    public static final int REPEATED_FAILURE_THRESHOLD = 3;

    private final RedisService redisService;

    public static String createKey(Long interviewId, int step) {
        return KEY_PREFIX + interviewId + ":" + step;
    }

    public static String createCauseKey(Long interviewId, int step, ProceedFailureCause cause) {
        return createKey(interviewId, step) + ":" + cause.name();
    }

    public void recordFailure(Long interviewId, int step, Long memberId, ProceedFailureCause cause) {
        String key = createKey(interviewId, step);
        long failCount;
        try {
            failCount = redisService.incrementKey(key);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 기록 실패 - interviewId: {}, step: {}", interviewId, step, e);
            return;
        }
        String causeKey = createCauseKey(interviewId, step, cause);
        try {
            redisService.incrementKey(causeKey);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 원인 기록 실패 - interviewId: {}, step: {}, cause: {}", interviewId, step, cause, e);
        }
        if (failCount >= REPEATED_FAILURE_THRESHOLD) {
            log.error("코드 리뷰 평가 반복 실패 - interviewId: {}, step: {}, memberId: {}, failCount: {}, causes: {}",
                    interviewId, step, memberId, failCount, describeCauses(interviewId, step));
        }
        try {
            redisService.expireKey(key, TTL);
            redisService.expireKey(causeKey, TTL);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 만료 설정 실패 - interviewId: {}, step: {}", interviewId, step, e);
        }
    }

    // 원인별 실패 횟수(예: LLM=1, REJECTED=0, DEADLINE=2). 읽지 못해도 반복 실패 로그는 남긴다.
    private String describeCauses(Long interviewId, int step) {
        List<String> causeKeys = Arrays.stream(ProceedFailureCause.values())
                .map(cause -> createCauseKey(interviewId, step, cause))
                .toList();
        try {
            Map<String, Object> counts = redisService.multiGet(causeKeys);
            return Arrays.stream(ProceedFailureCause.values())
                    .map(cause -> cause.name() + "="
                            + Objects.toString(counts.get(createCauseKey(interviewId, step, cause)), "0"))
                    .collect(Collectors.joining(", "));
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 원인 읽기 실패 - interviewId: {}, step: {}", interviewId, step, e);
            return "읽지 못함";
        }
    }

    public void clear(Long interviewId, int step) {
        try {
            redisService.deleteKeys(allKeys(interviewId, step));
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 삭제 실패 - interviewId: {}, step: {}", interviewId, step, e);
        }
    }

    private static String[] allKeys(Long interviewId, int step) {
        String[] keys = new String[ProceedFailureCause.values().length + 1];
        keys[0] = createKey(interviewId, step);
        for (ProceedFailureCause cause : ProceedFailureCause.values()) {
            keys[cause.ordinal() + 1] = createCauseKey(interviewId, step, cause);
        }
        return keys;
    }
}
