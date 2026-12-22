package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.List;

/**
 * 꼬리질문 답변 채점 LLM 호출의 입력. 1·2번째 답변은 답변 채점과 다음 질문, 3번째 답변은 답변 채점과 종합 피드백이다.
 * 핵심 포인트가 들어 있으므로 로그에는 식별 값만 남긴다.
 *
 * @param previousTurns 이번 질문 앞의 꼬리질문과 저장된 답변(순번 순서)
 * @param currentTurn   이번 꼬리질문과 낸 답변
 */
public record CodeReviewAnswerCommand(
        Long interviewId,
        CodeReviewProblemContext problem,
        CodeReviewReviewContext review,
        List<CodeReviewTurn> previousTurns,
        CodeReviewTurn currentTurn
) {

    public CodeReviewAnswerCommand {
        previousTurns = List.copyOf(previousTurns);
    }

    public boolean isLast() {
        return currentTurn.questionOrder() == CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT;
    }

    @Override
    public String toString() {
        return "CodeReviewAnswerCommand[interviewId=" + interviewId + ", questionOrder=" + currentTurn.questionOrder()
                + "]";
    }
}
