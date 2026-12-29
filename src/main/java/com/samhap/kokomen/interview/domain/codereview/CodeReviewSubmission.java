package com.samhap.kokomen.interview.domain.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.COMMENT_BODY_LENGTH;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.COMMENT_FORMAT;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.COMMENT_LINE_RANGE;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.EMPTY_REVIEW;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REVIEW_FORMAT;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.SUMMARY_TOO_LONG;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.TOO_MANY_COMMENTS;

import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * 검사를 마친 리뷰 제출본. 코멘트 번호(commentNo)는 배열 순서대로 1부터 붙인 값이고 API의 comment_id다.
 *
 * <p>검사는 {@link #from(JsonNode, int)} 한곳에서 dev.kokomen.kr 목의 K(리뷰)·z(코멘트) 함수와 같은 순서로 하고, 처음 어긴 규칙의
 * 문구로 400을 던진다. 목은 값의 타입(객체·배열·문자열·정수)까지 보고 문구를 정하므로 요청 DTO로 바꾸지 않고 JSON을 그대로 받는다.
 * 글자 수는 {@code String.length()}(JS {@code .length}와 같다)로 세고, 비었는지는 JS {@code trim()}과 같은
 * {@link SystemDesignText#normalize(String)}로 본다. 본문과 총평은 자르거나 다듬지 않고 받은 그대로 담는다. 모르는 필드는 버린다.
 */
public record CodeReviewSubmission(
        List<Comment> comments,
        String summary
) {

    public static final int MAX_COMMENT_COUNT = 30;
    public static final int MAX_COMMENT_BODY_LENGTH = 1_000;
    public static final int MAX_SUMMARY_LENGTH = 2_000;

    private static final String COMMENTS_FIELD = "comments";
    private static final String SUMMARY_FIELD = "summary";
    private static final String START_LINE_FIELD = "start_line";
    private static final String END_LINE_FIELD = "end_line";
    private static final String BODY_FIELD = "body";
    private static final int FIRST_COMMENT_NO = 1;
    private static final BigDecimal FIRST_LINE = BigDecimal.ONE;

    public CodeReviewSubmission {
        comments = List.copyOf(comments);
    }

    /**
     * 본문 형식(객체, comments 배열, summary 문자열) → 코멘트 수 → 총평 길이 → 코멘트와 총평이 모두 빔 → 코멘트마다(배열 순서) 형식 →
     * 줄 범위 → 본문 순서다.
     *
     * @param body      요청 본문. 본문이 없으면 null이다
     * @param lineCount 문제 코드의 줄 수. 줄 범위 검사와 그 문구에 쓴다
     */
    public static CodeReviewSubmission from(JsonNode body, int lineCount) {
        if (body == null || !body.isObject()) {
            throw new BadRequestException(REVIEW_FORMAT.getMessage());
        }
        JsonNode comments = body.get(COMMENTS_FIELD);
        JsonNode summary = body.get(SUMMARY_FIELD);
        if (comments == null || !comments.isArray() || summary == null || !summary.isString()) {
            throw new BadRequestException(REVIEW_FORMAT.getMessage());
        }
        if (comments.size() > MAX_COMMENT_COUNT) {
            throw new BadRequestException(TOO_MANY_COMMENTS.getMessage());
        }
        String summaryText = summary.stringValue();
        if (summaryText.length() > MAX_SUMMARY_LENGTH) {
            throw new BadRequestException(SUMMARY_TOO_LONG.getMessage());
        }
        if (comments.isEmpty() && SystemDesignText.normalize(summaryText).isEmpty()) {
            throw new BadRequestException(EMPTY_REVIEW.getMessage());
        }
        List<Comment> parsed = new ArrayList<>();
        for (JsonNode element : comments) {
            parsed.add(readComment(element, FIRST_COMMENT_NO + parsed.size(), lineCount));
        }
        return new CodeReviewSubmission(parsed, summaryText);
    }

    private static Comment readComment(JsonNode element, int commentNo, int lineCount) {
        if (element == null || !element.isObject()) {
            throw new BadRequestException(COMMENT_FORMAT.getMessage());
        }
        Integer startLine = readLine(element.get(START_LINE_FIELD), lineCount);
        Integer endLine = readLine(element.get(END_LINE_FIELD), lineCount);
        if (startLine == null || endLine == null || startLine > endLine) {
            throw new BadRequestException(COMMENT_LINE_RANGE.formatMessage(lineCount));
        }
        JsonNode body = element.get(BODY_FIELD);
        if (body == null || !body.isString()) {
            throw new BadRequestException(COMMENT_BODY_LENGTH.getMessage());
        }
        String bodyText = body.stringValue();
        if (SystemDesignText.normalize(bodyText).isEmpty() || bodyText.length() > MAX_COMMENT_BODY_LENGTH) {
            throw new BadRequestException(COMMENT_BODY_LENGTH.getMessage());
        }
        return new Comment(commentNo, startLine, endLine, bodyText);
    }

    // JS의 typeof === "number" && Number.isInteger(값) && 1 ≤ 값 ≤ 줄 수. 3.0처럼 정수 값의 실수도 정수다. 아니면 null이다.
    private static Integer readLine(JsonNode line, int lineCount) {
        if (line == null || !line.isNumber()) {
            return null;
        }
        // 1e400처럼 double을 넘는 값은 Infinity로 읽혀 BigDecimal로 바꿀 수 없다(빈 값). JS의 Number.isInteger(Infinity)도 false다.
        Optional<BigDecimal> decimal = line.decimalValueOpt();
        if (decimal.isEmpty()) {
            return null;
        }
        BigDecimal value = decimal.get();
        if (value.stripTrailingZeros().scale() > 0
                || value.compareTo(FIRST_LINE) < 0 || value.compareTo(BigDecimal.valueOf(lineCount)) > 0) {
            return null;
        }
        return value.intValueExact();
    }

    /**
     * 검사를 마친 코멘트 하나. 줄 범위는 {@code 1 ≤ startLine ≤ endLine ≤ 줄 수}이고 본문은 1~{@value #MAX_COMMENT_BODY_LENGTH}자다.
     */
    public record Comment(
            int commentNo,
            int startLine,
            int endLine,
            String body
    ) {
    }
}
