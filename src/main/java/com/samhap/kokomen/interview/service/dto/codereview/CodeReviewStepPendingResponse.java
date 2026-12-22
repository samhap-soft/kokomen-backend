package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.tool.InterviewProceedState;

/**
 * 결과가 아직 저장되지 않은 제출의 평가 상태. proceedState는 LLM_PENDING(평가 중)이나 LLM_FAILED(실패, 다시 낼 수 있다)다.
 */
public record CodeReviewStepPendingResponse(
        InterviewProceedState proceedState
) implements CodeReviewStepResultResponse {
}
