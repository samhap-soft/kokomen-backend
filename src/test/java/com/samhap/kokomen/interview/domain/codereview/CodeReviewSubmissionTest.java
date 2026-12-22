package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// 목 mock-handlers.js의 K(리뷰)·z(코멘트) 함수와 같은 검사 순서와 문구다. 줄 수는 시드 코드의 63줄이다.
class CodeReviewSubmissionTest {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();
    private static final int LINE_COUNT = 63;
    private static final String REVIEW_FORMAT = "리뷰 형식이 맞지 않아요.";
    private static final String TOO_MANY_COMMENTS = "코멘트는 30개까지 달 수 있어요.";
    private static final String SUMMARY_TOO_LONG = "총평은 2000자까지 적을 수 있어요.";
    private static final String EMPTY_REVIEW = "코멘트나 총평 중 하나는 적어 주세요.";
    private static final String COMMENT_FORMAT = "코멘트 형식이 맞지 않아요.";
    private static final String COMMENT_LINE_RANGE = "코멘트 위치는 1~63줄 안에서 시작 줄부터 끝 줄 순서로 정해 주세요.";
    private static final String COMMENT_BODY_LENGTH = "코멘트 본문은 1~1000자로 적어 주세요.";

    @Test
    void 코멘트와_총평을_받은_그대로_담고_코멘트_번호를_배열_순서대로_붙인다() {
        CodeReviewSubmission submission = parse("""
                {"comments": [
                  {"start_line": 41, "end_line": 45, "body": "  쿠폰 소유자를 확인하지 않아요.  ", "comment_id": 99},
                  {"start_line": 23, "end_line": 23, "body": "트랜잭션이 없어요.", "extra": true}
                ], "summary": " 총평이에요. ", "unknown": 1}
                """);

        assertAll(
                () -> assertThat(submission.comments()).containsExactly(
                        new Comment(1, 41, 45, "  쿠폰 소유자를 확인하지 않아요.  "),
                        new Comment(2, 23, 23, "트랜잭션이 없어요.")),
                () -> assertThat(submission.summary()).isEqualTo(" 총평이에요. ")
        );
    }

    @Test
    void 총평만_있거나_코멘트만_있어도_된다() {
        assertAll(
                () -> assertThat(parse("{\"comments\": [], \"summary\": \"총평만 적었어요.\"}").comments()).isEmpty(),
                () -> assertThat(parse("""
                        {"comments": [{"start_line": 1, "end_line": 1, "body": "패키지 이름"}], "summary": ""}
                        """).summary()).isEmpty()
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"리뷰\"", "3", "{\"summary\": \"\"}", "{\"comments\": {}, \"summary\": \"\"}",
            "{\"comments\": [], \"summary\": null}", "{\"comments\": [], \"summary\": 3}", "{\"comments\": []}",
            "{\"comments\": \"[]\", \"summary\": \"\"}"})
    void 본문이_객체가_아니거나_코멘트가_배열이_아니거나_총평이_문자열이_아니면_형식_오류다(String body) {
        assertRejected(body, REVIEW_FORMAT);
    }

    @Test
    void 본문이_없으면_형식_오류다() {
        assertThatThrownBy(() -> CodeReviewSubmission.from(null, LINE_COUNT))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(REVIEW_FORMAT);
    }

    // 개수를 원소보다 먼저 보므로 31개 중 형식이 틀린 원소가 있어도 개수 문구다. 총평 길이보다도 먼저다.
    @Test
    void 코멘트가_30개를_넘으면_원소와_총평을_보기_전에_개수_오류다() {
        String comments = IntStream.range(0, 31)
                .mapToObj(index -> index == 0 ? "\"형식이 틀린 원소\"" : validComment(1, 1, "본문"))
                .collect(Collectors.joining(","));

        assertRejected("{\"comments\": [" + comments + "], \"summary\": \"" + "가".repeat(2001) + "\"}",
                TOO_MANY_COMMENTS);
    }

    @Test
    void 코멘트는_30개까지_받는다() {
        String comments = IntStream.range(0, 30)
                .mapToObj(index -> validComment(1, 1, "본문 " + index))
                .collect(Collectors.joining(","));

        assertThat(parse("{\"comments\": [" + comments + "], \"summary\": \"\"}").comments()).hasSize(30);
    }

    @Test
    void 총평이_2000자를_넘으면_오류이고_2000자는_받는다() {
        assertAll(
                () -> assertRejected("{\"comments\": [], \"summary\": \"" + "가".repeat(2001) + "\"}",
                        SUMMARY_TOO_LONG),
                () -> assertThat(parse("{\"comments\": [], \"summary\": \"" + "가".repeat(2000) + "\"}").summary())
                        .hasSize(2000)
        );
    }

    // JS trim()은 NBSP(U+00A0)와 BOM(U+FEFF)을 지우고 폭 없는 공백(U+200B)은 남긴다.
    @Test
    void 코멘트가_없고_총평이_JS_trim으로_비면_오류다() {
        assertAll(
                () -> assertRejected("{\"comments\": [], \"summary\": \"\"}", EMPTY_REVIEW),
                () -> assertRejected("{\"comments\": [], \"summary\": \" \\n\\t \"}", EMPTY_REVIEW),
                () -> assertRejected("{\"comments\": [], \"summary\": \"\\u00a0\\ufeff\"}", EMPTY_REVIEW),
                () -> assertThat(parse("{\"comments\": [], \"summary\": \"\\u200b\"}").summary()).isEqualTo("\u200b")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"코멘트\"", "[23, 23, \"본문\"]", "7"})
    void 코멘트_원소가_객체가_아니면_코멘트_형식_오류다(String element) {
        assertRejected("{\"comments\": [" + element + "], \"summary\": \"\"}", COMMENT_FORMAT);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"start_line\": 0, \"end_line\": 1, \"body\": \"본문\"}",
            "{\"start_line\": 1, \"end_line\": 64, \"body\": \"본문\"}",
            "{\"start_line\": 10, \"end_line\": 9, \"body\": \"본문\"}",
            "{\"start_line\": 1.5, \"end_line\": 2, \"body\": \"본문\"}",
            "{\"start_line\": \"3\", \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": true, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": null, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": 1e20, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": 1e400, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": -1e400, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": 1, \"end_line\": 1e400, \"body\": \"본문\"}",
            "{\"start_line\": -1, \"end_line\": 3, \"body\": \"본문\"}",
            "{\"start_line\": 0, \"end_line\": 0, \"body\": \"\"}"
    })
    void 줄이_정수가_아니거나_1에서_줄_수_밖이거나_순서가_틀리면_위치_오류다(String element) {
        assertRejected("{\"comments\": [" + element + "], \"summary\": \"\"}", COMMENT_LINE_RANGE);
    }

    @Test
    void 위치_문구의_줄_수는_문제_코드의_줄_수다() {
        assertThatThrownBy(() -> CodeReviewSubmission.from(json(
                "{\"comments\": [{\"start_line\": 11, \"end_line\": 11, \"body\": \"본문\"}], \"summary\": \"\"}"), 10))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("코멘트 위치는 1~10줄 안에서 시작 줄부터 끝 줄 순서로 정해 주세요.");
    }

    // JS Number.isInteger(3.0)은 true다.
    @Test
    void 줄_범위_경계와_정수_값의_실수를_받는다() {
        CodeReviewSubmission submission = parse("""
                {"comments": [
                  {"start_line": 1, "end_line": 63, "body": "전체"},
                  {"start_line": 63, "end_line": 63, "body": "마지막 줄"},
                  {"start_line": 3.0, "end_line": 4.0, "body": "실수로 보낸 정수"}
                ], "summary": ""}
                """);

        assertThat(submission.comments()).extracting(Comment::startLine, Comment::endLine)
                .containsExactly(tuple(1, 63), tuple(63, 63), tuple(3, 4));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "123", "\"\"", "\"   \\n \"", "[\"본문\"]"})
    void 본문이_문자열이_아니거나_JS_trim으로_비면_본문_오류다(String body) {
        assertRejected("{\"comments\": [{\"start_line\": 1, \"end_line\": 1, \"body\": " + body + "}], "
                + "\"summary\": \"\"}", COMMENT_BODY_LENGTH);
    }

    @Test
    void 본문이_없으면_본문_오류다() {
        assertRejected("{\"comments\": [{\"start_line\": 1, \"end_line\": 1}], \"summary\": \"\"}",
                COMMENT_BODY_LENGTH);
    }

    // 글자 수는 JS .length와 같은 UTF-16 코드 단위다. 이모지 하나가 2자다.
    @Test
    void 본문은_1000자까지_받고_이모지는_2자로_센다() {
        assertAll(
                () -> assertThat(parse(reviewWithBody("가".repeat(1000))).comments().get(0).body()).hasSize(1000),
                () -> assertRejected(reviewWithBody("가".repeat(1001)), COMMENT_BODY_LENGTH),
                () -> assertThat(parse(reviewWithBody("😀".repeat(500))).comments()).hasSize(1),
                () -> assertRejected(reviewWithBody("😀".repeat(500) + "가"), COMMENT_BODY_LENGTH)
        );
    }

    // 코멘트를 배열 순서대로 하나씩 보고 처음 어긴 코멘트의 문구로 멈춘다.
    @Test
    void 앞_코멘트의_오류가_뒤_코멘트의_오류보다_먼저다() {
        assertAll(
                () -> assertRejected("""
                        {"comments": [{"start_line": 1, "end_line": 1, "body": " "}, "형식 오류"], "summary": ""}
                        """, COMMENT_BODY_LENGTH),
                () -> assertRejected("""
                        {"comments": [{"start_line": 1, "end_line": 1, "body": "본문"}, {"start_line": 0, "end_line": 1}],
                         "summary": ""}
                        """, COMMENT_LINE_RANGE)
        );
    }

    private static String validComment(int startLine, int endLine, String body) {
        return "{\"start_line\": " + startLine + ", \"end_line\": " + endLine + ", \"body\": \"" + body + "\"}";
    }

    private static String reviewWithBody(String body) {
        return "{\"comments\": [" + validComment(1, 1, body) + "], \"summary\": \"\"}";
    }

    private static CodeReviewSubmission parse(String body) {
        return CodeReviewSubmission.from(json(body), LINE_COUNT);
    }

    private static void assertRejected(String body, String message) {
        assertThatThrownBy(() -> parse(body))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(message);
    }

    private static JsonNode json(String body) {
        return MAPPER.readTree(body);
    }
}
