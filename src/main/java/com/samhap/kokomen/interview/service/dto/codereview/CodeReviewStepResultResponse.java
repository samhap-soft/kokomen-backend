package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.tool.InterviewProceedState;

/**
 * 리뷰 결과·꼬리질문 답변 결과 폴링 응답(기획안 5.4·5.6). 평가 중·실패는 proceed_state 하나만 주고, 완료는 그 제출을 처리한 결과까지 준다.
 */
public interface CodeReviewStepResultResponse {

    InterviewProceedState proceedState();
}
