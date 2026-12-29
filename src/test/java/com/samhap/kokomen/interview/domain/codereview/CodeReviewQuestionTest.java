package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewFixtureBuilder;
import org.junit.jupiter.api.Test;

class CodeReviewQuestionTest {

    @Test
    void 꼬리질문_순번은_1에서_3이고_LLM이_만든_질문은_500자로_자른다() {
        CodeReviewInterview codeReviewInterview = CodeReviewInterviewFixtureBuilder.builder().build();

        CodeReviewQuestion question = new CodeReviewQuestion(codeReviewInterview, 3, "가".repeat(600));

        assertAll(
                () -> assertThat(question.getQuestionOrder()).isEqualTo(3),
                () -> assertThat(question.getContent()).hasSize(500),
                () -> assertThat(question.isLast()).isTrue(),
                () -> assertThat(new CodeReviewQuestion(codeReviewInterview, 2, "질문").isLast()).isFalse(),
                () -> assertThatThrownBy(() -> new CodeReviewQuestion(codeReviewInterview, 0, "질문"))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> new CodeReviewQuestion(codeReviewInterview, 4, "질문"))
                        .isInstanceOf(IllegalArgumentException.class)
        );
    }
}
