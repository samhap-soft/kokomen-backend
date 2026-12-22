package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.global.domain.BaseEntity;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

/**
 * 면접관의 꼬리질문. 외부 question_id는 questionOrder(면접 안 순번 1~3)이고 DB PK는 내보내지 않는다. 1번은 리뷰 평가가, 2·3번은
 * 앞 답변의 채점이 만든다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_question", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_question_order",
                columnNames = {"code_review_interview_id", "question_order"})
})
public class CodeReviewQuestion extends BaseEntity {

    public static final int MAX_CONTENT_LENGTH = 500;

    private static final int FIRST_QUESTION_ORDER = 1;

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "code_review_interview_id", nullable = false)
    private CodeReviewInterview codeReviewInterview;

    @Column(name = "question_order", nullable = false)
    private Integer questionOrder;

    @Column(name = "content", nullable = false, length = MAX_CONTENT_LENGTH)
    private String content;

    public CodeReviewQuestion(CodeReviewInterview codeReviewInterview, int questionOrder, String content) {
        if (questionOrder < FIRST_QUESTION_ORDER || questionOrder > CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT) {
            throw new IllegalArgumentException("꼬리질문 순번은 %d~%d이어야 합니다: %d".formatted(FIRST_QUESTION_ORDER,
                    CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT, questionOrder));
        }
        this.codeReviewInterview = codeReviewInterview;
        this.questionOrder = questionOrder;
        // LLM이 만든 질문은 길이를 믿지 않고 저장 직전에 컬럼 한도로 자른다.
        this.content = SystemDesignText.truncate(content, MAX_CONTENT_LENGTH);
    }

    // 마지막 꼬리질문의 답변을 처리하면 면접이 끝나고 리포트가 만들어진다.
    public boolean isLast() {
        return questionOrder == CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT;
    }
}
