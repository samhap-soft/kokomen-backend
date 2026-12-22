package com.samhap.kokomen.interview.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.external.llm.ToolField;
import com.samhap.kokomen.global.external.llm.ToolFieldType;
import com.samhap.kokomen.global.external.llm.ToolSchema;
import org.junit.jupiter.api.Test;

class CodeReviewToolSchemasTest {

    // 핵심 포인트를 먼저 판정하고 코멘트를 판정한 뒤 피드백과 질문을 쓰게 하는 순서다. 번호는 정수로 받는다.
    @Test
    void 리뷰_평가_도구는_핵심_포인트_코멘트_판정_피드백_질문_순서이고_모두_required다() {
        ToolSchema schema = CodeReviewToolSchemas.review();

        ToolField corePoints = schema.fields().get(0);
        ToolField commentEvaluations = schema.fields().get(1);
        assertAll(
                () -> assertThat(schema.name()).isEqualTo("submit_code_review_evaluation"),
                () -> assertThat(schema.fields())
                        .extracting(ToolField::name, ToolField::type)
                        .containsExactly(tuple("core_points", ToolFieldType.OBJECT_ARRAY),
                                tuple("comment_evaluations", ToolFieldType.OBJECT_ARRAY),
                                tuple("answer_feedback", ToolFieldType.STRING),
                                tuple("next_question", ToolFieldType.STRING)),
                () -> assertThat(schema.requiredFields()).hasSize(4),
                () -> assertThat(corePoints.itemFields())
                        .extracting(ToolField::name, ToolField::type, ToolField::enumValues, ToolField::required)
                        .containsExactly(tuple("point_id", ToolFieldType.INTEGER, null, true),
                                tuple("evidence", ToolFieldType.STRING, null, true),
                                tuple("found_in_summary", ToolFieldType.STRING, java.util.List.of("YES", "NO"), true)),
                () -> assertThat(commentEvaluations.itemFields())
                        .extracting(ToolField::name, ToolField::type, ToolField::enumValues, ToolField::required)
                        .containsExactly(tuple("comment_id", ToolFieldType.INTEGER, null, true),
                                tuple("verdict", ToolFieldType.STRING,
                                        java.util.List.of("MATCHED", "VALID_EXTRA", "MINOR", "INVALID"), true),
                                tuple("matched_point_ids", ToolFieldType.INTEGER_ARRAY, null, true),
                                tuple("reason", ToolFieldType.STRING, null, true))
        );
    }

    // rank를 먼저 확정한 뒤 다음 질문을 설계하게 reasoning → rank → feedback → next_question 순서로 둔다.
    @Test
    void 답변_채점_도구는_reasoning_rank_feedback_next_question_순서다() {
        ToolSchema schema = CodeReviewToolSchemas.answer();

        assertAll(
                () -> assertThat(schema.name()).isEqualTo("submit_code_review_answer"),
                () -> assertThat(schema.fields()).extracting(ToolField::name)
                        .containsExactly("reasoning", "rank", "feedback", "next_question"),
                () -> assertThat(schema.fields().get(1).enumValues()).containsExactly("A", "B", "C", "D", "F"),
                () -> assertThat(schema.requiredFields()).hasSize(4)
        );
    }

    // 마지막 답변은 다음 질문 대신 종합 피드백 세 필드를 쓴다. 서버가 한 단락으로 잇는다.
    @Test
    void 마지막_답변_채점_도구는_다음_질문_없이_종합_피드백_세_필드를_쓴다() {
        ToolSchema schema = CodeReviewToolSchemas.end();

        assertAll(
                () -> assertThat(schema.name()).isEqualTo("submit_code_review_end"),
                () -> assertThat(schema.fields()).extracting(ToolField::name).containsExactly("reasoning", "rank",
                        "feedback", "strengths", "improvements", "learning_direction"),
                () -> assertThat(schema.requiredFields()).hasSize(6)
        );
    }
}
