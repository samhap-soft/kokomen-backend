package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.TEMPORARILY_UNAVAILABLE;

import com.samhap.kokomen.global.exception.RedisException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import java.time.Duration;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 코드 리뷰 평가 상태(Redis). 키는 면접 id와 단계다. 단계는 리뷰 평가가 {@value #REVIEW_STEP}이고 꼬리질문 답변 채점이 질문 순번(1~3)이다.
 * 기존 면접(질문 PK 기준)·시스템 설계 키와 접두사를 나눠 다른 폴링이 이 키를 읽지 않는다. 값은 LLM_PENDING·LLM_FAILED·COMPLETED만 쓴다.
 *
 * <p>워커가 결과 저장을 커밋한 뒤에 COMPLETED를 쓰므로, 결과가 저장됐는지는 이 값이 아니라 DB가 정한다. 조회와 폴링은 DB를 먼저 본다.
 */
@RequiredArgsConstructor
@Component
public class CodeReviewProceedStateStore {

    public static final String KEY_PREFIX = "code-review:proceed:state:";
    public static final Duration TTL = Duration.ofSeconds(300);
    public static final int REVIEW_STEP = 0;

    private final RedisService redisService;

    public static String createKey(Long interviewId, int step) {
        return KEY_PREFIX + interviewId + ":" + step;
    }

    public void markPending(Long interviewId, int step) {
        mark(interviewId, step, InterviewProceedState.LLM_PENDING);
    }

    public void markCompleted(Long interviewId, int step) {
        mark(interviewId, step, InterviewProceedState.COMPLETED);
    }

    public void markFailed(Long interviewId, int step) {
        mark(interviewId, step, InterviewProceedState.LLM_FAILED);
    }

    private void mark(Long interviewId, int step, InterviewProceedState state) {
        redisService.setValue(createKey(interviewId, step), state.name(), TTL);
    }

    /**
     * 결과가 저장되지 않은 단계의 평가 상태. Redis 오류는 내부 문구(레디스 예외 발생)의 500 대신 사용자 문구의 503으로 바꾼다. 면접 조회는
     * 이 예외를 받아 기본값으로 견딘다. 기록은 워커와 제출 스레드에서만 하고 그쪽이 오류를 따로 처리하므로 그대로 둔다.
     *
     * @throws ServiceUnavailableException Redis 오류로 읽지 못했으면 사용자 문구의 503(원인은 RedisException)
     */
    public CodeReviewEvaluationState findState(Long interviewId, int step) {
        try {
            Optional<InterviewProceedState> state = redisService.get(createKey(interviewId, step), String.class)
                    .map(InterviewProceedState::valueOf);
            return CodeReviewEvaluationState.from(state);
        } catch (RedisException e) {
            throw new ServiceUnavailableException(TEMPORARILY_UNAVAILABLE.getMessage(), e);
        }
    }
}
