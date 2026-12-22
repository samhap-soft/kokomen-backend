package com.samhap.kokomen.interview.service;

import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.interview.service.codereview.CodeReviewInterviewService;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewStartResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 코드 리뷰 면접 API의 진입점. 트랜잭션은 아래 서비스가 열고, 여기서는 진행 락처럼 트랜잭션 밖에서 해야 하는 순서를 맞춘다.
 */
@RequiredArgsConstructor
@Service
public class CodeReviewInterviewFacadeService {

    private final CodeReviewInterviewService codeReviewInterviewService;

    // 기존 시작 API처럼 진행 락을 잡지 않는다.
    public CodeReviewInterviewStartResponse startInterview(MemberAuth memberAuth) {
        return codeReviewInterviewService.start(memberAuth.memberId());
    }

    // 진행 락을 잡지 않는다. 평가 중에 새로고침해도 같은 리뷰·현재 질문과 평가 상태(cur_answer_proceed_state)를 바로 준다.
    public CodeReviewInterviewResponse findInterview(Long interviewId, MemberAuth memberAuth) {
        return codeReviewInterviewService.findInterview(interviewId, memberAuth.memberId());
    }
}
