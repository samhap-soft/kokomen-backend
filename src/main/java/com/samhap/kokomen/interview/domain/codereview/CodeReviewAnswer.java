package com.samhap.kokomen.interview.domain.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.ANSWER_LENGTH;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.domain.BaseEntity;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;

/**
 * 꼬리질문의 답변. 채점에 성공한 답변만 저장하고(채점 중·실패한 답변은 저장하지 않는다) 질문당 하나를 DB가 강제한다
 * (uk_code_review_answer_question_id). 답변은 다듬지 않고 받은 그대로 저장한다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_answer", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_answer_question_id", columnNames = {"question_id"})
})
public class CodeReviewAnswer extends BaseEntity {

    public static final int MAX_CONTENT_LENGTH = 3_000;
    public static final int MAX_FEEDBACK_LENGTH = 2_000;

    private static final String ANSWER_FIELD = "answer";

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "question_id", nullable = false)
    private CodeReviewQuestion question;

    @Column(name = "content", nullable = false, length = MAX_CONTENT_LENGTH)
    private String content;

    @Column(name = "answer_rank", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private AnswerRank answerRank;

    @Column(name = "feedback", nullable = false, length = MAX_FEEDBACK_LENGTH)
    private String feedback;

    public CodeReviewAnswer(CodeReviewQuestion question, String content, AnswerRank answerRank, String feedback) {
        this.question = question;
        this.content = content;
        this.answerRank = answerRank;
        // LLM 피드백은 길이를 믿지 않고 저장 직전에 컬럼 한도로 자른다.
        this.feedback = SystemDesignText.truncate(feedback, MAX_FEEDBACK_LENGTH);
    }

    /**
     * 답변 제출 본문에서 답변을 읽는다. 목의 Y 함수와 같이 본문이 객체이고 answer가 문자열이며, JS {@code trim()}으로 비지 않고
     * JS {@code .length}(UTF-16 코드 단위)로 {@value #MAX_CONTENT_LENGTH}자 이하여야 한다. 그렇지 않으면 모두 같은 길이 문구로 400이다.
     * 받은 값을 자르거나 다듬지 않는다.
     *
     * @param body 요청 본문. 본문이 없으면 null이다
     */
    public static String readContent(JsonNode body) {
        JsonNode answer = body != null && body.isObject() ? body.get(ANSWER_FIELD) : null;
        if (answer == null || !answer.isString()) {
            throw new BadRequestException(ANSWER_LENGTH.getMessage());
        }
        String content = answer.stringValue();
        if (SystemDesignText.normalize(content).isEmpty() || content.length() > MAX_CONTENT_LENGTH) {
            throw new BadRequestException(ANSWER_LENGTH.getMessage());
        }
        return content;
    }
}
