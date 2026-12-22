package com.samhap.kokomen.interview.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemContextFixture;
import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.CommentResult;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.PointResult;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// 서버 검증 규칙(기획안 4절, 작업 지시의 서버 검증)을 하나씩 고정한다. 어긋나면 ExternalApiException이라 워커가 LLM_FAILED로 끝낸다.
class CodeReviewReviewOutputReaderTest {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();
    // 핵심 포인트 3개(시드), 코멘트 5개(목 계약 입력), 총평 있음
    private static final CodeReviewReviewCommand COMMAND = new CodeReviewReviewCommand(41L,
            CodeReviewProblemContextFixture.orderService(), CodeReviewInterviewTestSupport.REVIEW_COMMENTS,
            CodeReviewInterviewTestSupport.REVIEW_SUMMARY);
    private static final String POINTS = """
            "core_points": [
              {"point_id": 1, "evidence": "2번 코멘트", "found_in_summary": "NO"},
              {"point_id": 2, "evidence": "없음", "found_in_summary": "NO"},
              {"point_id": 3, "evidence": "1번 코멘트", "found_in_summary": "NO"}
            ]""";
    private static final String COMMENTS = """
            "comment_evaluations": [
              {"comment_id": 1, "verdict": "MATCHED", "matched_point_ids": [3], "reason": "쿠폰 검증을 짚었어요."},
              {"comment_id": 2, "verdict": "MATCHED", "matched_point_ids": [1], "reason": "롤백 문제를 짚었어요."},
              {"comment_id": 3, "verdict": "VALID_EXTRA", "matched_point_ids": [], "reason": "500이 나요."},
              {"comment_id": 4, "verdict": "INVALID", "matched_point_ids": [], "reason": "일반적인 설계예요."},
              {"comment_id": 5, "verdict": "MINOR", "matched_point_ids": [], "reason": "정리 수준이에요."}
            ]""";
    private static final String TAIL = """
            "answer_feedback": "트랜잭션과 쿠폰 검증을 짚었어요.",
            "next_question": "같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?"
            """;

    private Logger readerLogger;
    private ListAppender<ILoggingEvent> readerLogs;

    @BeforeEach
    void setUp() {
        readerLogger = (Logger) LoggerFactory.getLogger(CodeReviewReviewOutputReader.class);
        readerLogs = new ListAppender<>();
        readerLogs.start();
        readerLogger.addAppender(readerLogs);
    }

    @AfterEach
    void tearDown() {
        readerLogger.detachAppender(readerLogs);
    }

    // 목의 판정 흉내(f)와 같은 입력·판정이면 결과도 목과 같다: 핵심 3개 중 2개, 유효 추가 1개, 등급 B.
    @Test
    void 판정을_읽고_is_found와_짚은_코멘트_번호와_등급을_서버가_정한다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS, COMMENTS, TAIL);

        assertAll(
                () -> assertThat(evaluation.points())
                        .extracting(PointResult::pointNo, PointResult::found, PointResult::matchedCommentNos)
                        .containsExactly(tuple(1, true, List.of(2)), tuple(2, false, List.of()),
                                tuple(3, true, List.of(1))),
                () -> assertThat(evaluation.comments())
                        .extracting(CommentResult::commentNo, CommentResult::verdict, CommentResult::matchedPointNos)
                        .containsExactly(tuple(1, CodeReviewCommentVerdict.MATCHED, List.of(3)),
                                tuple(2, CodeReviewCommentVerdict.MATCHED, List.of(1)),
                                tuple(3, CodeReviewCommentVerdict.VALID_EXTRA, List.of()),
                                tuple(4, CodeReviewCommentVerdict.INVALID, List.of()),
                                tuple(5, CodeReviewCommentVerdict.MINOR, List.of())),
                () -> assertThat(evaluation.foundCount()).isEqualTo(2),
                () -> assertThat(evaluation.validExtraCount()).isEqualTo(1),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.B),
                () -> assertThat(evaluation.feedback()).isEqualTo("트랜잭션과 쿠폰 검증을 짚었어요."),
                () -> assertThat(evaluation.firstQuestion()).startsWith("같은 상품을")
        );
    }

    // 총평에서만 짚은 포인트도 찾은 것이고, 이때 짚은 코멘트는 없다(기획안 5.7).
    @Test
    void 총평에서만_짚은_핵심_포인트는_찾았고_짚은_코멘트는_비어_있다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS.replace(
                "{\"point_id\": 2, \"evidence\": \"없음\", \"found_in_summary\": \"NO\"}",
                "{\"point_id\": 2, \"evidence\": \"총평\", \"found_in_summary\": \"YES\"}"), COMMENTS, TAIL);

        assertAll(
                () -> assertThat(evaluation.points().get(1).found()).isTrue(),
                () -> assertThat(evaluation.points().get(1).matchedCommentNos()).isEmpty(),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.A)
        );
    }

    // 한 코멘트가 둘 이상의 핵심 포인트를 짚을 수 있고, 같은 포인트를 여러 코멘트가 짚어도 포인트 수는 한 번 센다.
    @Test
    void 한_코멘트가_여러_핵심_포인트를_짚고_한_포인트를_여러_코멘트가_짚을_수_있다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS, COMMENTS
                .replace("\"comment_id\": 1, \"verdict\": \"MATCHED\", \"matched_point_ids\": [3]",
                        "\"comment_id\": 1, \"verdict\": \"MATCHED\", \"matched_point_ids\": [3, 1, 3]"), TAIL);

        assertAll(
                () -> assertThat(evaluation.comments().get(0).matchedPointNos()).containsExactly(1, 3),
                () -> assertThat(evaluation.points().get(0).matchedCommentNos()).containsExactly(1, 2),
                () -> assertThat(evaluation.foundCount()).isEqualTo(2)
        );
    }

    @Test
    void MATCHED가_아닌데_핵심_포인트_번호가_있으면_비우고_WARN을_남긴다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS, COMMENTS.replace(
                "\"comment_id\": 3, \"verdict\": \"VALID_EXTRA\", \"matched_point_ids\": []",
                "\"comment_id\": 3, \"verdict\": \"VALID_EXTRA\", \"matched_point_ids\": [2]"), TAIL);

        assertAll(
                () -> assertThat(evaluation.comments().get(2).matchedPointNos()).isEmpty(),
                () -> assertThat(evaluation.points().get(1).found()).isFalse(),
                () -> assertThat(readerLogs.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("commentNo: 3", "verdict: VALID_EXTRA");
                })
        );
    }

    // 서버는 MATCHED가 아닌 코멘트의 번호를 어차피 버린다. 모르는 번호나 정수가 아닌 값이라고 응답 전체를 실패로 보지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"[9]", "[\"x\"]", "[2, 9]"})
    void MATCHED가_아닌데_모르는_번호나_정수가_아닌_값이_있어도_비우고_WARN을_남긴다(String matchedPointIds) {
        CodeReviewReviewEvaluation evaluation = read(POINTS, COMMENTS.replace(
                "\"comment_id\": 4, \"verdict\": \"INVALID\", \"matched_point_ids\": []",
                "\"comment_id\": 4, \"verdict\": \"INVALID\", \"matched_point_ids\": " + matchedPointIds), TAIL);

        assertAll(
                () -> assertThat(evaluation.comments().get(3).matchedPointNos()).isEmpty(),
                () -> assertThat(readerLogs.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("commentNo: 4", "verdict: INVALID");
                })
        );
    }

    // 핵심 포인트에 묶지 못한 MATCHED다(실제 모델 점검의 코멘트 30개 리뷰에서 나왔다). 응답 전체를 버리면 같은 리뷰를 다시 내도 다시
    // 실패할 수 있어 판정을 바꾸고 WARN을 남긴다. 가산점(유효 추가 지적 2개 이상이면 한 단계 위)과 하나도 못 찾았을 때의 D/F 구분에
    // 넣지 않도록 보수적으로 MINOR로 바꾸고, 이 코멘트는 어느 핵심 포인트도 찾음으로 만들지 않는다.
    @Test
    void MATCHED인데_핵심_포인트_번호가_없으면_MINOR로_바꾸고_WARN을_남긴다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS, COMMENTS.replace(
                "\"comment_id\": 1, \"verdict\": \"MATCHED\", \"matched_point_ids\": [3]",
                "\"comment_id\": 1, \"verdict\": \"MATCHED\", \"matched_point_ids\": []"), TAIL);

        assertAll(
                () -> assertThat(evaluation.comments().get(0))
                        .extracting(CommentResult::commentNo, CommentResult::verdict, CommentResult::matchedPointNos)
                        .containsExactly(1, CodeReviewCommentVerdict.MINOR, List.of()),
                () -> assertThat(evaluation.points())
                        .extracting(PointResult::pointNo, PointResult::found)
                        .containsExactly(tuple(1, true), tuple(2, false), tuple(3, false)),
                () -> assertThat(evaluation.validExtraCount()).isEqualTo(1),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.C),
                () -> assertThat(readerLogs.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("commentNo: 1", "MINOR");
                })
        );
    }

    @Test
    void 핵심_포인트_판정이_빠지거나_겹치거나_모르는_번호면_실패한다() {
        assertAll(
                () -> assertRejected(POINTS.replace(
                        ",\n  {\"point_id\": 3, \"evidence\": \"1번 코멘트\", \"found_in_summary\": \"NO\"}", ""),
                        COMMENTS, TAIL, "빠진 핵심 포인트"),
                () -> assertRejected(POINTS.replace("\"point_id\": 3", "\"point_id\": 2"), COMMENTS, TAIL, "겹친"),
                () -> assertRejected(POINTS.replace("\"point_id\": 3", "\"point_id\": 4"), COMMENTS, TAIL, "모르는"),
                () -> assertRejected("\"core_points\": {}", COMMENTS, TAIL, "배열이 아닙니다")
        );
    }

    @Test
    void 코멘트_판정이_빠지거나_겹치거나_모르는_번호면_실패한다() {
        assertAll(
                () -> assertRejected(POINTS, COMMENTS.replace(
                        ",\n  {\"comment_id\": 5, \"verdict\": \"MINOR\", \"matched_point_ids\": [], "
                                + "\"reason\": \"정리 수준이에요.\"}", ""), TAIL, "빠진 코멘트"),
                () -> assertRejected(POINTS, COMMENTS.replace("\"comment_id\": 5", "\"comment_id\": 4"), TAIL, "겹친"),
                () -> assertRejected(POINTS, COMMENTS.replace("\"comment_id\": 5", "\"comment_id\": 6"), TAIL,
                        "모르는"),
                () -> assertRejected(POINTS, "\"comment_evaluations\": null", TAIL, "배열이 아닙니다")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"matched", "VALID", "", "NONE"})
    void verdict가_네_가지_이름_그대로가_아니면_실패한다(String verdict) {
        assertRejected(POINTS, COMMENTS.replace("\"verdict\": \"MINOR\"", "\"verdict\": \"" + verdict + "\""), TAIL,
                "verdict");
    }

    @Test
    void 짚은_핵심_포인트_번호에_모르는_번호가_있으면_실패한다() {
        assertRejected(POINTS, COMMENTS.replace("\"matched_point_ids\": [3]", "\"matched_point_ids\": [3, 9]"), TAIL,
                "matched_point_ids에 모르는 번호");
    }

    @Test
    void 총평이_비었는데_총평에서_찾았다고_하면_실패한다() {
        CodeReviewReviewCommand noSummary = new CodeReviewReviewCommand(41L, COMMAND.problem(), COMMAND.comments(),
                "  ");

        assertThatThrownBy(() -> CodeReviewReviewOutputReader.read(noSummary, json(POINTS.replace(
                "{\"point_id\": 2, \"evidence\": \"없음\", \"found_in_summary\": \"NO\"}",
                "{\"point_id\": 2, \"evidence\": \"총평\", \"found_in_summary\": \"YES\"}"), COMMENTS, TAIL)))
                .isInstanceOf(ExternalApiException.class)
                .hasMessageContaining("비어 있는 총평");
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "Y", "true", ""})
    void found_in_summary가_YES_NO가_아니면_실패한다(String value) {
        assertRejected(POINTS.replaceFirst("\"found_in_summary\": \"NO\"", "\"found_in_summary\": \"" + value + "\""),
                COMMENTS, TAIL, "found_in_summary");
    }

    @Test
    void 이유_피드백_질문이_비면_실패하고_질문이_500자를_넘어도_실패한다() {
        assertAll(
                () -> assertRejected(POINTS, COMMENTS.replace("\"reason\": \"500이 나요.\"", "\"reason\": \" \""), TAIL,
                        "reason"),
                () -> assertRejected(POINTS, COMMENTS, TAIL.replace("\"트랜잭션과 쿠폰 검증을 짚었어요.\"", "\"\""),
                        "answer_feedback"),
                () -> assertRejected(POINTS, COMMENTS, TAIL.replace(
                        "\"같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?\"", "null"), "next_question"),
                () -> assertRejected(POINTS, COMMENTS, TAIL.replace(
                        "\"같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?\"",
                        "\"" + "가".repeat(501) + "\""), "너무 깁니다")
        );
    }

    // 번호는 정수로 받는다. 정수 값의 실수(2.0)와 숫자만 있는 문자열("2")은 받고, 1.5와 "2번"은 실패다.
    @Test
    void 번호는_정수_값이나_숫자_문자열을_받고_그_밖은_실패한다() {
        assertAll(
                () -> assertThat(read(POINTS.replace("\"point_id\": 2", "\"point_id\": 2.0"),
                        COMMENTS.replace("\"comment_id\": 5", "\"comment_id\": \"5\""), TAIL).comments()).hasSize(5),
                () -> assertRejected(POINTS.replace("\"point_id\": 2", "\"point_id\": 1.5"), COMMENTS, TAIL,
                        "정수가 아닙니다"),
                () -> assertRejected(POINTS, COMMENTS.replace("\"comment_id\": 5", "\"comment_id\": \"5번\""), TAIL,
                        "정수가 아닙니다")
        );
    }

    @Test
    void 출력_글의_엔티티를_원래_문자로_되돌리고_앞뒤_공백을_지운다() {
        CodeReviewReviewEvaluation evaluation = read(POINTS,
                COMMENTS.replace("\"reason\": \"500이 나요.\"",
                        "\"reason\": \"  get()이 Optional&lt;Product&gt;를 풀어요.  \""),
                TAIL.replace("\"트랜잭션과 쿠폰 검증을 짚었어요.\"", "\"A &amp; B를 짚었어요.\""));

        assertAll(
                () -> assertThat(evaluation.comments().get(2).reason()).isEqualTo("get()이 Optional<Product>를 풀어요."),
                () -> assertThat(evaluation.feedback()).isEqualTo("A & B를 짚었어요.")
        );
    }

    @Test
    void 코멘트_없이_총평만_낸_리뷰는_빈_코멘트_판정을_받는다() {
        CodeReviewReviewCommand summaryOnly = new CodeReviewReviewCommand(41L, COMMAND.problem(), List.<Comment>of(),
                "트랜잭션이 없어서 실패하면 재고가 되돌아가지 않아요.");

        CodeReviewReviewEvaluation evaluation = CodeReviewReviewOutputReader.read(summaryOnly, json(POINTS.replace(
                "{\"point_id\": 1, \"evidence\": \"2번 코멘트\", \"found_in_summary\": \"NO\"}",
                "{\"point_id\": 1, \"evidence\": \"총평\", \"found_in_summary\": \"YES\"}"),
                "\"comment_evaluations\": []", TAIL));

        assertAll(
                () -> assertThat(evaluation.comments()).isEmpty(),
                () -> assertThat(evaluation.foundCount()).isEqualTo(1),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.C)
        );
    }

    private static CodeReviewReviewEvaluation read(String points, String comments, String tail) {
        return CodeReviewReviewOutputReader.read(COMMAND, json(points, comments, tail));
    }

    private static void assertRejected(String points, String comments, String tail, String messagePart) {
        assertThatThrownBy(() -> read(points, comments, tail))
                .isInstanceOf(ExternalApiException.class)
                .hasMessageContaining(messagePart);
    }

    private static JsonNode json(String points, String comments, String tail) {
        return MAPPER.readTree("{" + points + ",\n" + comments + ",\n" + tail + "}");
    }
}
