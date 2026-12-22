package com.samhap.kokomen.interview.service.codereview;

/**
 * 낡은 평가다. 평가하는 동안 같은 단계를 다시 내서(진행 락과 평가 상태가 TTL로 풀린 뒤) 이 평가의 시도가 지금 시도가 아니거나, 저장된
 * 리뷰 제출본이 평가한 제출본과 달라졌다. 평가는 저장·차감하지 않고 버린다. 평가 상태와 실패 횟수는 지금 시도의 것이므로 워커가
 * 건드리지 않고 로그만 남긴다.
 */
class CodeReviewStaleEvaluationException extends IllegalStateException {

    CodeReviewStaleEvaluationException(String message) {
        super(message);
    }
}
