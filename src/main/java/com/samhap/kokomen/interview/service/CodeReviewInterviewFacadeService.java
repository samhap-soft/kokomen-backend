package com.samhap.kokomen.interview.service;

import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission;
import com.samhap.kokomen.interview.service.codereview.CodeReviewEvaluationAsyncService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewInterviewService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewStartResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepResultResponse;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import com.samhap.kokomen.token.service.TokenFacadeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 코드 리뷰 면접 API의 진입점. 트랜잭션은 아래 서비스가 열고, 여기서는 진행 락처럼 트랜잭션 밖에서 해야 하는 순서를 맞춘다.
 * 진행 락은 시스템 설계와 같은 회원 단위 락(SystemDesignProceedLock)이라 같은 회원의 진행 요청은 면접 유형과 상관없이 하나씩만 처리한다.
 */
@RequiredArgsConstructor
@Service
public class CodeReviewInterviewFacadeService {

    private final CodeReviewInterviewService codeReviewInterviewService;
    private final CodeReviewReviewService codeReviewReviewService;
    private final CodeReviewEvaluationAsyncService codeReviewEvaluationAsyncService;
    private final SystemDesignProceedLock proceedLock;
    private final TokenFacadeService tokenFacadeService;

    // 기존 시작 API처럼 진행 락을 잡지 않는다.
    public CodeReviewInterviewStartResponse startInterview(MemberAuth memberAuth) {
        return codeReviewInterviewService.start(memberAuth.memberId());
    }

    // 진행 락을 잡지 않는다. 평가 중에 새로고침해도 같은 리뷰·현재 질문과 평가 상태(cur_answer_proceed_state)를 바로 준다.
    public CodeReviewInterviewResponse findInterview(Long interviewId, MemberAuth memberAuth) {
        return codeReviewInterviewService.findInterview(interviewId, memberAuth.memberId());
    }

    /**
     * 사전 검사(소유자 → 끝난 면접·평가가 끝났거나 평가 중인 리뷰) → 리뷰 검증 → 토큰 1개 보유 → 진행 락 → 락 안에서 준비(제출본 저장) →
     * 워커 제출 순서다. 목과 같이 상태를 입력보다 먼저 봐서, 평가 중에 다시 내면 내용과 상관없이 409 `이미 리뷰를 제출했어요.`다.
     * 락 안의 준비가 실패하면 여기서 락을 풀고, 워커에 넘긴 뒤에는 워커가 푼다. 토큰은 워커가 평가 저장에 성공한 뒤에 차감한다.
     *
     * @param body 요청 본문(JSON 그대로). 목처럼 값의 타입까지 보고 문구를 정하므로 DTO로 바꾸지 않는다. 본문이 없으면 null이다
     */
    public void submitReview(Long interviewId, JsonNode body, MemberAuth memberAuth) {
        Long memberId = memberAuth.memberId();
        int lineCount = codeReviewReviewService.precheck(interviewId, memberId);
        CodeReviewSubmission submission = CodeReviewSubmission.from(body, lineCount);
        tokenFacadeService.validateEnoughTokens(memberId, InterviewMode.TEXT.calculateRequiredTokenCountToAnswer(true));
        String lockValue = proceedLock.acquire(memberId);
        ReviewDraft draft;
        try {
            draft = codeReviewReviewService.prepare(interviewId, memberId, submission);
        } catch (RuntimeException e) {
            proceedLock.release(memberId, lockValue);
            throw e;
        }
        codeReviewEvaluationAsyncService.submitReview(draft, lockValue);
    }

    // 진행 락을 잡지 않는다. 평가 중에도 결과를 물을 수 있어야 한다.
    public CodeReviewStepResultResponse findReviewResult(Long interviewId, MemberAuth memberAuth) {
        return codeReviewReviewService.findReviewResult(interviewId, memberAuth.memberId());
    }
}
