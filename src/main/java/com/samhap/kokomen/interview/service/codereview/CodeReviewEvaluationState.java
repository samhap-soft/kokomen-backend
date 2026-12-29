package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.interview.tool.InterviewProceedState;
import java.util.Optional;

/**
 * 결과가 저장되지 않은 단계(리뷰 평가, 꼬리질문 답변 채점)의 Redis 평가 상태. 저장됐는지는 DB가 정하고, 저장되지 않은 단계만 이 값을
 * 본다. 워커는 저장을 커밋한 뒤에 COMPLETED를 쓰므로, DB를 읽은 뒤 Redis를 읽기 전에 워커가 끝나면 결과 없이 COMPLETED가 보인다.
 * 이때는 평가 중으로 본다(다음 조회가 저장된 결과를 읽는다).
 */
public enum CodeReviewEvaluationState {

    // 기록이 없다. 내지 않았거나, 실패 기록이 TTL로 사라졌거나, 배포 등으로 평가가 사라졌다.
    NONE,
    EVALUATING,
    FAILED,
    ;

    public static CodeReviewEvaluationState from(Optional<InterviewProceedState> state) {
        if (state.isEmpty()) {
            return NONE;
        }
        return switch (state.get()) {
            case LLM_PENDING, COMPLETED -> EVALUATING;
            case LLM_FAILED -> FAILED;
            // 코드 리뷰 평가는 음성 단계를 쓰지 않는다.
            case TTS_PENDING, TTS_FAILED -> NONE;
        };
    }
}
