package com.samhap.kokomen.interview.service.codereview;

/**
 * 평가하는 동안 리뷰를 다시 내서(진행 락과 평가 상태가 TTL로 풀린 뒤) 저장된 제출본이 평가한 제출본과 달라졌다. 앞 평가는 버린다.
 * 평가 상태와 실패 횟수는 새 제출본의 것이므로 워커가 건드리지 않는다.
 */
class CodeReviewStaleEvaluationException extends IllegalStateException {

    CodeReviewStaleEvaluationException(String message) {
        super(message);
    }
}
