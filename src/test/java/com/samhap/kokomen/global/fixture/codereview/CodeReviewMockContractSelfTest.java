package com.samhap.kokomen.global.fixture.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// 목 계약 비교가 실제로 어긋남을 잡는지 확인한다. 비교가 늘 비어 있으면 계약 테스트가 아무것도 지키지 않는다.
class CodeReviewMockContractSelfTest {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();
    private static final JsonNode MOCK = json("""
            {"stage": "REVIEW", "review": null, "cur_question_id": null, "items": [{"id": 1, "name": "a"}]}
            """);

    @Test
    void 같은_모양이면_어긋남이_없다() {
        assertThat(CodeReviewMockContract.differences(MOCK, json("""
                {"stage": "REVIEW", "review": null, "cur_question_id": null, "items": [{"id": 7, "name": "b"}]}
                """), Set.of("stage"))).isEmpty();
    }

    @Test
    void 키_빠짐_null_자리_타입_배열_길이_고정_값이_다르면_잡는다() {
        assertAll(
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "REVIEW", "cur_question_id": null, "items": [{"id": 1, "name": "a"}]}
                        """), Set.of())).singleElement().asString().contains("키가 다르다"),
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "REVIEW", "review": {}, "cur_question_id": null, "items": [{"id": 1, "name": "a"}]}
                        """), Set.of())).singleElement().asString().contains("review: 타입이 다르다"),
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "REVIEW", "review": null, "cur_question_id": "1", "items": [{"id": 1, "name": "a"}]}
                        """), Set.of())).singleElement().asString().contains("cur_question_id: 타입이 다르다"),
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "REVIEW", "review": null, "cur_question_id": null, "items": []}
                        """), Set.of())).singleElement().asString().contains("배열 길이가 다르다"),
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "FOLLOW_UP", "review": null, "cur_question_id": null,
                         "items": [{"id": 1, "name": "a"}]}
                        """), Set.of("stage"))).singleElement().asString().contains("stage: 값이 다르다"),
                () -> assertThat(CodeReviewMockContract.differences(MOCK, json("""
                        {"stage": "REVIEW", "review": null, "cur_question_id": null, "items": [{"id": 2, "name": "a"}]}
                        """), Set.of("items[].id"))).singleElement().asString().contains("items[0].id: 값이 다르다")
        );
    }

    private static JsonNode json(String value) {
        return MAPPER.readTree(value);
    }
}
