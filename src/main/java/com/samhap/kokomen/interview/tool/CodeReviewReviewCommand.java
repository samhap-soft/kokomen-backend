package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import java.util.List;

/**
 * 리뷰 평가 LLM 호출의 입력. comments는 제출 순서(번호 순서)이고 summary는 받은 그대로의 총평이다.
 * 핵심 포인트가 들어 있으므로 로그에는 식별 값만 남긴다.
 */
public record CodeReviewReviewCommand(
        Long interviewId,
        CodeReviewProblemContext problem,
        List<Comment> comments,
        String summary
) {

    public CodeReviewReviewCommand {
        comments = List.copyOf(comments);
    }

    public List<Integer> commentNos() {
        return comments.stream()
                .map(Comment::commentNo)
                .toList();
    }

    @Override
    public String toString() {
        return "CodeReviewReviewCommand[interviewId=" + interviewId + ", problemId=" + problem.problemId()
                + ", commentCount=" + comments.size() + "]";
    }
}
