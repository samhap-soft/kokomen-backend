package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.global.service.RedisService;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 같은 면접·같은 단계(리뷰 0, 꼬리질문 1~3)의 평가 실패(LLM_FAILED)가 연달아 쌓이는 것을 센다(Redis). 시스템 설계의 실패 카운터와 같은
 * 규칙이다. 실패마다 1을 더하고 그 단계의 평가가 성공하면 지운다. 키는 마지막 실패부터 {@link #TTL} 뒤에 사라진다. 사용자 동작은 바꾸지
 * 않는다(다시 내는 것을 막지 않는다). {@value #REPEATED_FAILURE_THRESHOLD}번째 실패부터는 실패할 때마다 ERROR 한 줄("반복 실패")을 남겨,
 * 큰 리뷰의 평가가 잘림으로 거듭 실패하는 것처럼 면접자가 그 단계를 넘길 수 없는 상황을 운영에서 알아채게 한다.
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

    public void recordFailure(Long interviewId, int step, Long memberId) {
        String key = createKey(interviewId, step);
        long failCount;
        try {
            failCount = redisService.incrementKey(key);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 기록 실패 - interviewId: {}, step: {}", interviewId, step, e);
            return;
        }
        if (failCount >= REPEATED_FAILURE_THRESHOLD) {
            log.error("코드 리뷰 평가 반복 실패 - interviewId: {}, step: {}, memberId: {}, failCount: {}", interviewId, step,
                    memberId, failCount);
        }
        try {
            redisService.expireKey(key, TTL);
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 만료 설정 실패 - interviewId: {}, step: {}", interviewId, step, e);
        }
    }

    public void clear(Long interviewId, int step) {
        try {
            redisService.deleteKey(createKey(interviewId, step));
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 평가 실패 횟수 삭제 실패 - interviewId: {}, step: {}", interviewId, step, e);
        }
    }
}
