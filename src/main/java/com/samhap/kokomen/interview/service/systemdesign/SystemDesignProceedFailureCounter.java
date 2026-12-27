package com.samhap.kokomen.interview.service.systemdesign;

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
 * 같은 면접·같은 질문의 채점 실패(LLM_FAILED)가 연달아 쌓이는 것을 센다(Redis). 실패마다 1을 더하고, 그 질문의 채점이 성공하면 지운다.
 * 키는 면접 id와 질문 순번이고, 횟수 키와 원인 키는 모두 마지막 실패부터 {@link #TTL} 뒤에 함께 사라진다. 사용자 동작은 바꾸지 않는다(다시
 * 내는 것을 막지 않는다). {@value #REPEATED_FAILURE_THRESHOLD}번째 실패부터는 실패할 때마다 ERROR 한 줄("반복 실패")을 남겨, 마지막 답변
 * 평가가 잘림으로 거듭 실패하는 것처럼 면접자가 그 질문을 넘길 수 없는 상황을 운영에서 알아채게 한다. 실패마다 원인(LLM, 제출 거절, 시작 마감
 * 초과)도 따로 세어 그 줄에 함께 남긴다. 요청이 몰려 다시 낸 제출이 거절되거나 늦게 시작해 쌓인 "반복 실패"를 잘림 반복과 가르려는 것이다.
 *
 * <p>운영 신호일 뿐이라 Redis 오류는 WARN만 남기고 삼킨다. 채점 결과 기록(LLM_FAILED·COMPLETED)과 진행 락 해제를 막지 않는다.
 * 횟수를 올린 뒤 만료 설정만 실패하면 이미 아는 횟수로 반복 실패 알림은 남긴다. 횟수를 올린 응답을 잃거나 만료 설정이 실패하면 키가
 * TTL 없이 남을 수 있고, 그 질문의 다음 실패(모든 키에 TTL을 다시 건다)나 성공(지운다) 때 정리된다.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class SystemDesignProceedFailureCounter {

    public static final String KEY_PREFIX = "system-design:proceed:fail-count:";
    public static final Duration TTL = Duration.ofHours(1);
    public static final int REPEATED_FAILURE_THRESHOLD = 3;

    private final RedisService redisService;

    public static String createKey(Long interviewId, int questionOrder) {
        return KEY_PREFIX + interviewId + ":" + questionOrder;
    }

    public static String createCauseKey(Long interviewId, int questionOrder, ProceedFailureCause cause) {
        return createKey(interviewId, questionOrder) + ":" + cause.name();
    }

    private static String[] allKeys(Long interviewId, int questionOrder) {
        String[] keys = new String[ProceedFailureCause.values().length + 1];
        keys[0] = createKey(interviewId, questionOrder);
        for (ProceedFailureCause cause : ProceedFailureCause.values()) {
            keys[cause.ordinal() + 1] = createCauseKey(interviewId, questionOrder, cause);
        }
        return keys;
    }

    public void recordFailure(Long interviewId, int questionOrder, Long memberId, ProceedFailureCause cause) {
        String key = createKey(interviewId, questionOrder);
        long failCount;
        try {
            failCount = redisService.incrementKey(key);
        } catch (RuntimeException e) {
            log.warn("시스템 설계 답변 채점 실패 횟수 기록 실패 - interviewId: {}, questionOrder: {}", interviewId,
                    questionOrder, e);
            return;
        }
        String causeKey = createCauseKey(interviewId, questionOrder, cause);
        try {
            redisService.incrementKey(causeKey);
        } catch (RuntimeException e) {
            log.warn("시스템 설계 답변 채점 실패 원인 기록 실패 - interviewId: {}, questionOrder: {}, cause: {}", interviewId,
                    questionOrder, cause, e);
        }
        if (failCount >= REPEATED_FAILURE_THRESHOLD) {
            log.error("시스템 설계 답변 채점 반복 실패 - interviewId: {}, questionOrder: {}, memberId: {}, failCount: {}, "
                    + "causes: {}", interviewId, questionOrder, memberId, failCount,
                    describeCauses(interviewId, questionOrder));
        }
        // 원인 키는 이번 원인만이 아니라 모두 연속 실패 횟수 키와 같은 만료로 다시 건다. 이번 원인만 늘리면 앞 원인의 키가 먼저 사라져, 반복
        // 실패 로그의 원인 합이 횟수보다 작아진다. 없는 키(아직 없던 원인)는 그대로 없다.
        try {
            for (String counterKey : allKeys(interviewId, questionOrder)) {
                redisService.expireKey(counterKey, TTL);
            }
        } catch (RuntimeException e) {
            log.warn("시스템 설계 답변 채점 실패 횟수 만료 설정 실패 - interviewId: {}, questionOrder: {}", interviewId,
                    questionOrder, e);
        }
    }

    // 원인별 실패 횟수(예: LLM=1, REJECTED=0, DEADLINE=2). 읽지 못해도 반복 실패 로그는 남긴다.
    private String describeCauses(Long interviewId, int questionOrder) {
        List<String> causeKeys = Arrays.stream(ProceedFailureCause.values())
                .map(cause -> createCauseKey(interviewId, questionOrder, cause))
                .toList();
        try {
            Map<String, Object> counts = redisService.multiGet(causeKeys);
            return Arrays.stream(ProceedFailureCause.values())
                    .map(cause -> cause.name() + "="
                            + Objects.toString(counts.get(createCauseKey(interviewId, questionOrder, cause)), "0"))
                    .collect(Collectors.joining(", "));
        } catch (RuntimeException e) {
            log.warn("시스템 설계 답변 채점 실패 원인 읽기 실패 - interviewId: {}, questionOrder: {}", interviewId,
                    questionOrder, e);
            return "읽지 못함";
        }
    }

    public void clear(Long interviewId, int questionOrder) {
        try {
            redisService.deleteKeys(allKeys(interviewId, questionOrder));
        } catch (RuntimeException e) {
            log.warn("시스템 설계 답변 채점 실패 횟수 삭제 실패 - interviewId: {}, questionOrder: {}", interviewId,
                    questionOrder, e);
        }
    }
}
