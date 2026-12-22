package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 한 면접의 꼬리질문(순번 순서)과 질문 PK별 저장된 답변. 한 트랜잭션에서 함께 읽어 서로 어긋나지 않게 한다.
 */
public record CodeReviewDialogue(
        List<CodeReviewQuestion> questions,
        Map<Long, CodeReviewAnswer> answersByQuestionId
) {

    public Set<Long> answeredQuestionIds() {
        return answersByQuestionId.keySet();
    }

    public int answerCount() {
        return answersByQuestionId.size();
    }

    public Optional<CodeReviewAnswer> findAnswer(CodeReviewQuestion question) {
        return Optional.ofNullable(answersByQuestionId.get(question.getId()));
    }

    // 답이 저장된 질문(순번 순서). 면접 조회의 지난 질문과 리포트의 피드백이 같은 기준이다.
    public List<CodeReviewQuestion> answeredQuestions() {
        return questions.stream()
                .filter(question -> answersByQuestionId.containsKey(question.getId()))
                .toList();
    }

    /**
     * @throws IllegalStateException 답이 저장되지 않은 질문이면
     */
    public CodeReviewAnswer readAnswer(CodeReviewQuestion question) {
        return findAnswer(question).orElseThrow(() -> new IllegalStateException(
                "답변이 저장되지 않은 꼬리질문입니다. questionOrder: " + question.getQuestionOrder()));
    }
}
