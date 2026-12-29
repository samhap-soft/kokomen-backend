package com.samhap.kokomen.interview.domain.codereview;

import lombok.Getter;

/**
 * 코드 리뷰 면접의 사용자 오류 문구. 프론트가 message를 그대로 보여 주므로 문구가 곧 계약이다. 문구는 dev.kokomen.kr 목
 * (mock-handlers.js)과 같고, 검증 문구의 숫자는 목처럼 쉼표 없이 쓴다. 진행 락의 409·503 문구는 시스템 설계와 같은
 * SystemDesignProceedLock이 낸다.
 */
@Getter
public enum CodeReviewErrorMessage {

    INTERVIEW_NOT_FOUND("면접을 찾을 수 없어요."),
    NOT_OWNER("본인의 면접만 볼 수 있어요."),
    QUESTION_NOT_FOUND("질문을 찾을 수 없어요."),
    // Redis 장애 등으로 평가 상태를 읽지 못했을 때(503). 시스템 설계와 같은 문구다.
    TEMPORARILY_UNAVAILABLE("일시적인 문제로 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요."),

    PROBLEM_UNAVAILABLE("지금은 출제할 코드 리뷰 문제가 없어요. 잠시 후 다시 시도해 주세요."),

    REVIEW_ALREADY_SUBMITTED("이미 리뷰를 제출했어요."),
    REVIEW_NOT_SUBMITTED("아직 리뷰를 제출하지 않았어요."),

    INTERVIEW_FINISHED("이미 끝난 면접이에요."),
    REVIEW_NOT_EVALUATED("리뷰를 제출하고 평가가 끝난 뒤에 답할 수 있어요."),
    NOT_CURRENT_QUESTION("지금 질문이 아니에요."),
    ANSWER_ALREADY_SUBMITTED("이미 답변을 제출했어요."),

    REPORT_NOT_READY("면접이 끝나야 리포트를 볼 수 있어요."),

    // 리뷰 검증 문구. CodeReviewSubmission이 목의 K(리뷰)·z(코멘트) 함수와 같은 순서로 검사한다.
    REVIEW_FORMAT("리뷰 형식이 맞지 않아요."),
    TOO_MANY_COMMENTS("코멘트는 30개까지 달 수 있어요."),
    SUMMARY_TOO_LONG("총평은 2000자까지 적을 수 있어요."),
    EMPTY_REVIEW("코멘트나 총평 중 하나는 적어 주세요."),
    COMMENT_FORMAT("코멘트 형식이 맞지 않아요."),
    // %d는 문제 코드의 줄 수다.
    COMMENT_LINE_RANGE("코멘트 위치는 1~%d줄 안에서 시작 줄부터 끝 줄 순서로 정해 주세요."),
    COMMENT_BODY_LENGTH("코멘트 본문은 1~1000자로 적어 주세요."),
    // 답변 검증 문구. 목의 Y 함수와 같다.
    ANSWER_LENGTH("답변은 1~3000자로 적어 주세요."),
    ;

    private final String message;

    CodeReviewErrorMessage(String message) {
        this.message = message;
    }

    public String formatMessage(Object... args) {
        return message.formatted(args);
    }
}
