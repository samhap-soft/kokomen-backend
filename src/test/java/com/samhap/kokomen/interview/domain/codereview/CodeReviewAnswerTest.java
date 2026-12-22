package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewFixtureBuilder;
import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

// 목 mock-handlers.js의 Y(답변) 함수와 같은 검사와 문구다.
class CodeReviewAnswerTest {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();
    private static final String ANSWER_LENGTH = "답변은 1~3000자로 적어 주세요.";

    @Test
    void 답변을_자르거나_다듬지_않고_받은_그대로_읽는다() {
        assertAll(
                () -> assertThat(read("{\"answer\": \"  동시에 주문하면 재고가 음수가 돼요.  \", \"x\": 1}"))
                        .isEqualTo("  동시에 주문하면 재고가 음수가 돼요.  "),
                () -> assertThat(read("{\"answer\": \"" + "가".repeat(3000) + "\"}")).hasSize(3000)
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"답변\"", "{}", "{\"answer\": null}", "{\"answer\": 123}",
            "{\"answer\": \"\"}", "{\"answer\": \" \\n\\u00a0\"}", "{\"answer\": [\"답변\"]}"})
    void 답변이_문자열이_아니거나_JS_trim으로_비면_길이_오류다(String body) {
        assertThatThrownBy(() -> read(body))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(ANSWER_LENGTH);
    }

    @Test
    void 답변이_3000자를_넘거나_본문이_없으면_길이_오류다() {
        assertAll(
                () -> assertThatThrownBy(() -> read("{\"answer\": \"" + "가".repeat(3001) + "\"}"))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage(ANSWER_LENGTH),
                () -> assertThatThrownBy(() -> CodeReviewAnswer.readContent(null))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage(ANSWER_LENGTH)
        );
    }

    // LLM 피드백은 길이를 믿지 않고 저장 직전에 컬럼 한도로 자른다.
    @Test
    void 피드백은_2000자로_자른다() {
        CodeReviewQuestion question = new CodeReviewQuestion(CodeReviewInterviewFixtureBuilder.builder().build(), 1,
                "같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?");

        CodeReviewAnswer answer = new CodeReviewAnswer(question, "재고가 음수가 돼요.", AnswerRank.B, "가".repeat(2100));

        assertThat(answer.getFeedback()).hasSize(2000);
    }

    private static String read(String body) {
        return CodeReviewAnswer.readContent(MAPPER.readTree(body));
    }
}
