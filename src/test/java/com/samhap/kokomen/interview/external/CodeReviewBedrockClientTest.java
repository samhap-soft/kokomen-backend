package com.samhap.kokomen.interview.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseClient;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseProperties;
import com.samhap.kokomen.global.external.bedrock.DocumentJsonConverter;
import com.samhap.kokomen.global.fixture.bedrock.BedrockConversePropertiesFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewAnswerCommandFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemContextFixture;
import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.interview.tool.CodeReviewSystemMessages;
import com.samhap.kokomen.interview.tool.CodeReviewUserMessages;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;

/**
 * 리뷰 평가 클라이언트의 요청 배선과 응답 처리를 Spring 없이 본다. BedrockConverseClient는 실물로 만들고 SDK 클라이언트만 목으로 둬서
 * 캐시포인트 부착, tool_use 추출, 도구 입력 파싱이 실제 코드로 검증되게 한다.
 */
class CodeReviewBedrockClientTest {

    private static final String REVIEW_TOOL_NAME = "submit_code_review_evaluation";
    private static final String ANSWER_TOOL_NAME = "submit_code_review_answer";
    private static final String END_TOOL_NAME = "submit_code_review_end";
    private static final long INTERVIEW_ID = 41L;

    private BedrockRuntimeClient bedrockRuntimeClient;
    private CodeReviewBedrockClient client;
    private Logger clientLogger;
    private ListAppender<ILoggingEvent> clientLogs;

    @BeforeEach
    void setUp() {
        bedrockRuntimeClient = mock(BedrockRuntimeClient.class);
        client = clientWith(BedrockConversePropertiesFixture.create());
        clientLogger = (Logger) LoggerFactory.getLogger(CodeReviewBedrockClient.class);
        clientLogs = new ListAppender<>();
        clientLogs.start();
        clientLogger.addAppender(clientLogs);
    }

    @AfterEach
    void tearDown() {
        clientLogger.detachAppender(clientLogs);
    }

    @Test
    void 리뷰_평가_요청은_system_하나와_user_하나에_도구를_강제한다() {
        // given
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(REVIEW_TOOL_NAME, reviewInput()));
        CodeReviewReviewCommand command = command();

        // when
        client.evaluateReview(command);

        // then
        ConverseRequest request = captureRequest();
        assertAll(
                () -> assertThat(request.modelId()).isEqualTo("us.anthropic.claude-sonnet-4-6"),
                () -> assertThat(request.inferenceConfig().maxTokens()).isEqualTo(4096),
                () -> assertThat(request.inferenceConfig().temperature()).isEqualTo(0.2f),
                () -> assertThat(request.toolConfig().tools()).hasSize(1),
                () -> assertThat(request.toolConfig().tools().get(0).toolSpec().name()).isEqualTo(REVIEW_TOOL_NAME),
                () -> assertThat(request.toolConfig().toolChoice().tool().name()).isEqualTo(REVIEW_TOOL_NAME),
                () -> assertThat(inputSchemaPropertyNames(request))
                        .containsExactly("core_points", "comment_evaluations", "answer_feedback", "next_question"),
                () -> assertThat(request.system()).hasSize(2),
                () -> assertThat(request.system().get(0).text())
                        .isEqualTo(CodeReviewSystemMessages.review(command.problem())),
                () -> assertThat(request.system().get(1).cachePoint()).isNotNull(),
                () -> assertThat(request.messages()).singleElement().satisfies(message -> {
                    assertThat(message.role()).isEqualTo(ConversationRole.USER);
                    assertThat(message.content().get(0).text()).isEqualTo(CodeReviewUserMessages.review(command));
                })
        );
    }

    // 운영 값에서 다른 maxTokens 키와 겹치지 않는 값으로, 리뷰 평가 전용 maxTokens와 평가 temperature를 읽는지 본다.
    @Test
    void 리뷰_평가는_전용_maxTokens와_평가_temperature를_읽는다() {
        // given
        CodeReviewBedrockClient distinctClient = clientWith(BedrockConversePropertiesFixture.builder()
                .codeReviewReviewMaxTokens(3333)
                .evaluationTemperature(0.3f)
                .build());
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(REVIEW_TOOL_NAME, reviewInput()));

        // when
        distinctClient.evaluateReview(command());

        // then
        ConverseRequest request = captureRequest();
        assertAll(
                () -> assertThat(request.inferenceConfig().maxTokens()).isEqualTo(3333),
                () -> assertThat(request.inferenceConfig().temperature()).isEqualTo(0.3f)
        );
    }

    @Test
    void 도구_입력을_서버가_검사한_판정으로_돌려준다() {
        // given
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(REVIEW_TOOL_NAME, reviewInput()));

        // when
        CodeReviewReviewEvaluation evaluation = client.evaluateReview(command());

        // then
        assertAll(
                () -> assertThat(evaluation.foundCount()).isEqualTo(2),
                () -> assertThat(evaluation.validExtraCount()).isEqualTo(1),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.B),
                () -> assertThat(evaluation.firstQuestion()).isEqualTo("같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?")
        );
    }

    // maxTokens에서 잘리면 stopReason이 tool_use가 아니다. 다시 내도 되풀이될 수 있어 몇 토큰에서 잘렸는지 ERROR로 남긴다.
    @Test
    void 응답이_maxTokens에서_잘리면_ERROR를_남기고_실패한다() {
        // given
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class))).willReturn(ConverseResponse.builder()
                .stopReason(StopReason.MAX_TOKENS)
                .usage(TokenUsage.builder().inputTokens(5_000).outputTokens(4_096).totalTokens(9_096).build())
                .output(ConverseOutput.builder()
                        .message(Message.builder().role(ConversationRole.ASSISTANT)
                                .content(ContentBlock.fromText("잘린 응답")).build())
                        .build())
                .build());

        // when & then
        assertThatThrownBy(() -> client.evaluateReview(command()))
                .isInstanceOf(ExternalApiException.class)
                .hasMessageContaining("tool_use가 아닙니다");
        assertThat(clientLogs.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).contains("maxTokens에서 잘렸습니다", "callType: REVIEW",
                    "interviewId: 41", "outputTokens: 4096");
        });
    }

    // 소켓 타임아웃·스로틀링 등 SDK 예외는 원인을 남긴 실패로 감싼다. 워커가 LLM_FAILED로 끝낸다.
    @Test
    void SDK_예외는_원인을_남긴_ExternalApiException으로_감싼다() {
        // given
        SdkClientException timeout = SdkClientException.create("Read timed out");
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class))).willThrow(timeout);

        // when & then
        assertThatThrownBy(() -> client.evaluateReview(command()))
                .isInstanceOf(ExternalApiException.class)
                .hasMessage("코드 리뷰 평가 호출에 실패했습니다.")
                .hasCause(timeout);
    }

    @Test
    void 판정_검증에_실패하면_그대로_ExternalApiException이다() {
        // given
        Map<String, Document> input = reviewInput();
        input.put("comment_evaluations", Document.fromList(List.of()));
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(REVIEW_TOOL_NAME, input));

        // when & then
        assertThatThrownBy(() -> client.evaluateReview(command()))
                .isInstanceOf(ExternalApiException.class)
                .hasMessageContaining("빠진 코멘트");
    }

    @Test
    void 답변_채점_요청은_답변_전용_maxTokens와_도구를_쓰고_등급_피드백_다음_질문을_돌려준다() {
        // given
        CodeReviewBedrockClient distinctClient = clientWith(BedrockConversePropertiesFixture.builder()
                .codeReviewAnswerMaxTokens(1111)
                .build());
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class))).willReturn(toolUseResponse(ANSWER_TOOL_NAME,
                answerInput("B", "  두 요청이 같은 재고를 읽는 경로를 짚었어요.  ", "쿠폰을 적용하는 부분에서는 어떤가요?")));
        CodeReviewAnswerCommand command = CodeReviewAnswerCommandFixture.answerOf(1, "재고가 음수가 돼요.");

        // when
        CodeReviewAnswerEvaluation evaluation = distinctClient.evaluateAnswer(command);

        // then
        ConverseRequest request = captureRequest();
        assertAll(
                () -> assertThat(request.inferenceConfig().maxTokens()).isEqualTo(1111),
                () -> assertThat(request.toolConfig().toolChoice().tool().name()).isEqualTo(ANSWER_TOOL_NAME),
                () -> assertThat(request.system().get(0).text())
                        .isEqualTo(CodeReviewSystemMessages.answer(command.problem())),
                () -> assertThat(request.messages().get(0).content().get(0).text())
                        .isEqualTo(CodeReviewUserMessages.answer(command)),
                () -> assertThat(evaluation).isEqualTo(new CodeReviewAnswerEvaluation(AnswerRank.B,
                        "두 요청이 같은 재고를 읽는 경로를 짚었어요.", "쿠폰을 적용하는 부분에서는 어떤가요?"))
        );
    }

    @Test
    void 답변_채점의_등급이_A에서_F가_아니거나_피드백이나_다음_질문이_비면_실패한다() {
        CodeReviewAnswerCommand command = CodeReviewAnswerCommandFixture.answerOf(1, "답변");
        for (Map<String, Document> input : List.of(answerInput("a", "피드백", "질문"), answerInput("S", "피드백", "질문"),
                answerInput("B", " ", "질문"), answerInput("B", "피드백", ""),
                answerInput("B", "피드백", "가".repeat(501)))) {
            given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                    .willReturn(toolUseResponse(ANSWER_TOOL_NAME, input));

            assertThatThrownBy(() -> client.evaluateAnswer(command)).isInstanceOf(ExternalApiException.class);
        }
    }

    // 종합 피드백은 세 필드를 한 단락으로 잇고 interview.total_feedback 한도로 자른다. 세 필드가 모두 비면 실패다.
    @Test
    void 마지막_답변_채점은_마지막_답변_전용_maxTokens를_쓰고_종합_피드백을_이어_붙인다() {
        // given
        CodeReviewBedrockClient distinctClient = clientWith(BedrockConversePropertiesFixture.builder()
                .codeReviewEndMaxTokens(2222)
                .build());
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class))).willReturn(toolUseResponse(END_TOOL_NAME,
                endInput("C", "예외를 삼키면 롤백되지 않는다는 점을 짚었어요.", "트랜잭션과 쿠폰 검증을 짚었어요.",
                        "동시에 들어오는 요청은 따라가 보지 않았어요.", "같은 데이터를 두 요청이 함께 바꾸는 상황을 따라가 보세요.")));
        CodeReviewAnswerCommand command = CodeReviewAnswerCommandFixture.answerOf(3, "예외를 그대로 던지겠어요.");

        // when
        CodeReviewEndEvaluation evaluation = distinctClient.evaluateEnd(command);

        // then
        ConverseRequest request = captureRequest();
        assertAll(
                () -> assertThat(request.inferenceConfig().maxTokens()).isEqualTo(2222),
                () -> assertThat(request.toolConfig().toolChoice().tool().name()).isEqualTo(END_TOOL_NAME),
                () -> assertThat(request.system().get(0).text())
                        .isEqualTo(CodeReviewSystemMessages.end(command.problem())),
                () -> assertThat(evaluation.rank()).isEqualTo(AnswerRank.C),
                () -> assertThat(evaluation.feedback()).isEqualTo("예외를 삼키면 롤백되지 않는다는 점을 짚었어요."),
                () -> assertThat(evaluation.totalFeedback()).isEqualTo("트랜잭션과 쿠폰 검증을 짚었어요. "
                        + "동시에 들어오는 요청은 따라가 보지 않았어요. 같은 데이터를 두 요청이 함께 바꾸는 상황을 따라가 보세요.")
        );
    }

    @Test
    void 종합_피드백이_모두_비면_실패하고_한도를_넘으면_자른다() {
        CodeReviewAnswerCommand command = CodeReviewAnswerCommandFixture.answerOf(3, "답변");
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(END_TOOL_NAME, endInput("B", "피드백", " ", "", " ")));
        assertThatThrownBy(() -> client.evaluateEnd(command))
                .isInstanceOf(ExternalApiException.class)
                .hasMessageContaining("종합 피드백");

        given(bedrockRuntimeClient.converse(any(ConverseRequest.class)))
                .willReturn(toolUseResponse(END_TOOL_NAME,
                        endInput("B", "피드백", "가".repeat(1500), "나".repeat(1500), "")));
        assertThat(client.evaluateEnd(command).totalFeedback()).hasSize(Interview.MAX_TOTAL_FEEDBACK_LENGTH);
    }

    private CodeReviewBedrockClient clientWith(BedrockConverseProperties properties) {
        return new CodeReviewBedrockClient(new BedrockConverseClient(bedrockRuntimeClient, properties,
                objectMapper()), properties);
    }

    private static CodeReviewReviewCommand command() {
        return new CodeReviewReviewCommand(INTERVIEW_ID, CodeReviewProblemContextFixture.orderService(),
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS, CodeReviewInterviewTestSupport.REVIEW_SUMMARY);
    }

    // 목 계약 입력과 같은 판정: 1·2번 코멘트가 핵심 3·1을 짚었고, 3번은 유효한 추가 지적, 4번은 틀림, 5번은 사소함.
    private static Map<String, Document> reviewInput() {
        Map<String, Document> input = new java.util.LinkedHashMap<>();
        input.put("core_points", Document.fromList(List.of(
                point(1, "2번 코멘트", "NO"), point(2, "없음", "NO"), point(3, "1번 코멘트", "NO"))));
        input.put("comment_evaluations", Document.fromList(List.of(
                comment(1, "MATCHED", List.of(3)), comment(2, "MATCHED", List.of(1)),
                comment(3, "VALID_EXTRA", List.of()), comment(4, "INVALID", List.of()),
                comment(5, "MINOR", List.of()))));
        input.put("answer_feedback", Document.fromString("트랜잭션과 쿠폰 검증을 짚었어요."));
        input.put("next_question", Document.fromString("같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?"));
        return input;
    }

    private static Map<String, Document> answerInput(String rank, String feedback, String nextQuestion) {
        Map<String, Document> input = new java.util.LinkedHashMap<>();
        input.put("reasoning", Document.fromString("문제 파악 2, 근거 1"));
        input.put("rank", Document.fromString(rank));
        input.put("feedback", Document.fromString(feedback));
        input.put("next_question", Document.fromString(nextQuestion));
        return input;
    }

    private static Map<String, Document> endInput(String rank, String feedback, String strengths, String improvements,
                                                  String learningDirection) {
        Map<String, Document> input = new java.util.LinkedHashMap<>();
        input.put("reasoning", Document.fromString("문제 파악 2, 근거 2"));
        input.put("rank", Document.fromString(rank));
        input.put("feedback", Document.fromString(feedback));
        input.put("strengths", Document.fromString(strengths));
        input.put("improvements", Document.fromString(improvements));
        input.put("learning_direction", Document.fromString(learningDirection));
        return input;
    }

    private static Document point(int pointId, String evidence, String foundInSummary) {
        return Document.fromMap(Map.of("point_id", Document.fromNumber(pointId),
                "evidence", Document.fromString(evidence), "found_in_summary", Document.fromString(foundInSummary)));
    }

    private static Document comment(int commentId, String verdict, List<Integer> matchedPointIds) {
        return Document.fromMap(Map.of("comment_id", Document.fromNumber(commentId),
                "verdict", Document.fromString(verdict),
                "matched_point_ids", Document.fromList(matchedPointIds.stream().map(Document::fromNumber).toList()),
                "reason", Document.fromString("판정 이유예요.")));
    }

    private static ConverseResponse toolUseResponse(String toolName, Map<String, Document> input) {
        return ConverseResponse.builder()
                .stopReason(StopReason.TOOL_USE)
                .usage(TokenUsage.builder().inputTokens(5_000).outputTokens(900).totalTokens(5_900).build())
                .output(ConverseOutput.builder()
                        .message(Message.builder()
                                .role(ConversationRole.ASSISTANT)
                                .content(ContentBlock.fromToolUse(ToolUseBlock.builder()
                                        .toolUseId("tool-use-1")
                                        .name(toolName)
                                        .input(Document.fromMap(input))
                                        .build()))
                                .build())
                        .build())
                .build();
    }

    @SuppressWarnings("unchecked")
    private static List<String> inputSchemaPropertyNames(ConverseRequest request) {
        Map<String, Object> schema = (Map<String, Object>) DocumentJsonConverter.toJavaObject(
                request.toolConfig().tools().get(0).toolSpec().inputSchema().json());
        return List.copyOf(((Map<String, Object>) schema.get("properties")).keySet());
    }

    private ConverseRequest captureRequest() {
        ArgumentCaptor<ConverseRequest> captor = ArgumentCaptor.forClass(ConverseRequest.class);
        verify(bedrockRuntimeClient, times(1)).converse(captor.capture());
        return captor.getValue();
    }

    private static ObjectMapper objectMapper() {
        return Jackson2CompatibleJsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }
}
