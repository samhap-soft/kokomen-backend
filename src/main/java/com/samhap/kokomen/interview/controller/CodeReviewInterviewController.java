package com.samhap.kokomen.interview.controller;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.INTERVIEW_NOT_FOUND;

import com.samhap.kokomen.global.annotation.Authentication;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.interview.service.CodeReviewInterviewFacadeService;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewStartResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewReportResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepResultResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RequiredArgsConstructor
@RequestMapping("/api/v1/interviews/code-review")
@RestController
public class CodeReviewInterviewController {

    private final CodeReviewInterviewFacadeService codeReviewInterviewFacadeService;

    // 요청 본문은 받지 않는다. 난이도는 BASIC이고 문제는 서버가 ACTIVE BASIC 문제 중에서 고른다.
    @PostMapping
    public ResponseEntity<CodeReviewInterviewStartResponse> startInterview(
            @Authentication MemberAuth memberAuth
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(codeReviewInterviewFacadeService.startInterview(memberAuth));
    }

    @GetMapping("/{interviewId}")
    public ResponseEntity<CodeReviewInterviewResponse> findInterview(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId
    ) {
        return ResponseEntity.ok(
                codeReviewInterviewFacadeService.findInterview(parseInterviewId(interviewId), memberAuth));
    }

    // 평가는 워커가 하고 결과는 리뷰 결과 조회로 폴링한다. 토큰은 평가가 저장된 뒤에 차감한다.
    // 본문은 목처럼 값의 타입까지 보고 문구를 정하려고 JSON 그대로 받는다. 본문이 없으면 상태 검사 뒤 형식 오류(400)다.
    @PostMapping("/{interviewId}/review")
    public ResponseEntity<Void> submitReview(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId,
            @RequestBody(required = false) JsonNode request
    ) {
        codeReviewInterviewFacadeService.submitReview(parseInterviewId(interviewId), request, memberAuth);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{interviewId}/review")
    public ResponseEntity<CodeReviewStepResultResponse> findReviewResult(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId
    ) {
        return ResponseEntity.ok(
                codeReviewInterviewFacadeService.findReviewResult(parseInterviewId(interviewId), memberAuth));
    }

    // questionId는 면접 안 꼬리질문 순번(1~3)이다. 채점은 워커가 하고 결과는 답변 결과 조회로 폴링한다.
    // 본문은 목처럼 값의 타입까지 보고 문구를 정하려고 JSON 그대로 받는다. 본문이 없으면 상태 검사 뒤 길이 오류(400)다.
    @PostMapping("/{interviewId}/questions/{questionId}/answers")
    public ResponseEntity<Void> submitAnswer(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId,
            @PathVariable String questionId,
            @RequestBody(required = false) JsonNode request
    ) {
        codeReviewInterviewFacadeService.submitAnswer(parseInterviewId(interviewId), parseQuestionOrder(questionId),
                request, memberAuth);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{interviewId}/questions/{questionId}")
    public ResponseEntity<CodeReviewStepResultResponse> findAnswerResult(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId,
            @PathVariable String questionId
    ) {
        return ResponseEntity.ok(codeReviewInterviewFacadeService.findAnswerResult(parseInterviewId(interviewId),
                parseQuestionOrder(questionId), memberAuth));
    }

    // 면접이 끝나야 볼 수 있다(409). 리포트 점수·종합 피드백은 마지막 답변을 저장할 때 함께 저장했다.
    @GetMapping("/{interviewId}/report")
    public ResponseEntity<CodeReviewReportResponse> findReport(
            @Authentication MemberAuth memberAuth,
            @PathVariable String interviewId
    ) {
        return ResponseEntity.ok(
                codeReviewInterviewFacadeService.findReport(parseInterviewId(interviewId), memberAuth));
    }

    // 면접을 가리키지 못하는 경로 값(숫자가 아님, 빈 값, long 범위 밖)은 잘못된 입력(400)이 아니라 없는 면접(404)으로 답한다.
    private static Long parseInterviewId(String interviewId) {
        try {
            return Long.parseLong(interviewId.trim());
        } catch (NumberFormatException e) {
            throw new NotFoundException(INTERVIEW_NOT_FOUND.getMessage());
        }
    }

    // 질문을 가리키지 못하는 경로 값은 null로 넘긴다. 답변 제출에서는 지금 질문이 아니고(409), 결과 조회에서는 없는 질문이다(404).
    private static Integer parseQuestionOrder(String questionId) {
        try {
            return Integer.parseInt(questionId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
