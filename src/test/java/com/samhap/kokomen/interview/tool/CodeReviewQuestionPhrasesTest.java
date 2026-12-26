package com.samhap.kokomen.interview.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 꼬리질문 금지 낱말 검사. 1·2회차 실제 LLM 점검에서 면접 중에 보인 질문(리뷰 첫 질문, 다음 꼬리질문) 57개로 걸림과 안 걸림을 고정한다.
 * 1회차 노출 4개(두 판정자 모두 노출)는 걸리고, 면접자가 짚은 포인트에 "막 통과한 직후"를 쓴 1개는 노출이 아닌데 걸린다(알려진 거짓 양성).
 * 2회차 27개는 하나도 걸리지 않는다. 자료는 아카이브의 판정 묶음에서 그대로 옮겼다(codereview/llm-check-questions.json).
 */
class CodeReviewQuestionPhrasesTest {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("recordedQuestions")
    void 실제_점검_질문으로_금지_낱말_검사의_걸림과_안_걸림을_고정한다(String key, String question,
                                                    List<String> expectedPhrases) {
        assertThat(CodeReviewQuestionPhrases.find(question)).containsExactlyElementsOf(expectedPhrases);
    }

    @Test
    void 점검_자료는_1회차_30개_중_5개가_걸리고_2회차_27개는_걸리지_않는다() {
        List<JsonNode> questions = readQuestions();

        assertAll(
                () -> assertThat(questions).filteredOn(question -> question.get("round").asInt() == 1).hasSize(30)
                        .filteredOn(question -> !question.get("phrases").isEmpty()).hasSize(5),
                () -> assertThat(questions).filteredOn(question -> question.get("round").asInt() == 1)
                        .filteredOn(question -> question.get("exposure").asBoolean()).hasSize(4)
                        .allSatisfy(question -> assertThat(question.get("phrases").isEmpty()).isFalse()),
                () -> assertThat(questions).filteredOn(question -> question.get("round").asInt() == 2).hasSize(27)
                        .allSatisfy(question -> assertThat(question.get("phrases").isEmpty()).isTrue())
        );
    }

    // QUESTION_RULES가 금지한 말(빠진 처리를 드러내는 말, 결함이 생기는 자리를 가리키는 말)은 모두 서버 검사에도 걸린다. 규칙의 문구가
    // 바뀌어 여기서 빠지면 이 테스트가 알린다. 금지 목록은 따옴표로 묶여 있어 따옴표째 찾는다("바로"는 목록 밖에도 나와 그냥 찾으면 늘 참).
    @ParameterizedTest
    @ValueSource(strings = {"바로", "곧바로", "그대로", "~만 하고", "확인 없이", "하지 않고", "같은 값을 읽는다",
            "앞 요청이 저장하기 전에 다음 요청이 검사한다", "검사를 통과한다", "두 단계 사이", "끼어든다"})
    void 질문_규칙의_금지_낱말은_모두_서버_검사에_걸린다(String bannedPhrase) {
        assertAll(
                () -> assertThat(CodeReviewPromptFragments.QUESTION_RULES).contains("\"" + bannedPhrase + "\""),
                () -> assertThat(CodeReviewQuestionPhrases.find(bannedPhrase)).isNotEmpty()
        );
    }

    // "바로잡다"는 고친다는 뜻이라 빠진 처리를 드러내지 않는다. 활용형은 어간으로 걸린다.
    @Test
    void 바로잡는다는_걸리지_않고_통과와_끼어의_활용형은_걸린다() {
        assertAll(
                () -> assertThat(CodeReviewQuestionPhrases.find("L23의 문제를 바로잡으려면 어떻게 하겠어요?")).isEmpty(),
                () -> assertThat(CodeReviewQuestionPhrases.find("두 요청이 각각 검사를 통과하면 어떻게 되나요?"))
                        .containsExactly("통과"),
                () -> assertThat(CodeReviewQuestionPhrases.find("다른 요청이 그 사이에 끼어들면 어떻게 되나요?"))
                        .containsExactly("끼어"),
                () -> assertThat(CodeReviewQuestionPhrases.find("쿠폰을 찾기만 하고 넘어가면 어떻게 되나요?"))
                        .containsExactly("만 하고")
        );
    }

    private static Stream<Arguments> recordedQuestions() {
        return readQuestions().stream()
                .map(question -> Arguments.of(question.get("round").asInt() + "회차 " + question.get("key").asString(),
                        question.get("text").asString(),
                        question.get("phrases").valueStream().map(JsonNode::asString).toList()));
    }

    private static List<JsonNode> readQuestions() {
        try (InputStream input = CodeReviewQuestionPhrasesTest.class
                .getResourceAsStream("/codereview/llm-check-questions.json")) {
            return MAPPER.readTree(input).get("questions").valueStream().toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
