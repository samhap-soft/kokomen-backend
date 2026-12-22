package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 코드 리뷰 면접 LLM 호출의 user 메시지. 면접자 입력(코멘트, 총평, 답변)과 LLM이 만들어 저장한 문장(질문)을 모두 이스케이프해 데이터
 * 영역(태그) 안에 넣는다. 면접자가 태그를 닫고 지시를 끼워 넣는 것을 막는다. 코멘트 앞에는 줄 범위를 {@code [L12-L15]}처럼 붙인다.
 */
public final class CodeReviewUserMessages {

    private static final String LINE_SEPARATOR = "\n";
    private static final String NONE = "(없음)";

    private CodeReviewUserMessages() {
    }

    /**
     * 리뷰 평가. 코멘트(번호 순서)와 총평이다. 코멘트가 없거나 총평이 비었으면 (없음)으로 적는다.
     */
    public static String review(CodeReviewReviewCommand command) {
        return SystemDesignSystemMessages.joinBlocks(
                reviewComments(command.comments()),
                reviewSummary(command.summary()));
    }

    static String reviewComments(List<Comment> comments) {
        if (comments.isEmpty()) {
            return SystemDesignSystemMessages.tagged("review_comments", NONE);
        }
        return SystemDesignSystemMessages.tagged("review_comments", comments.stream()
                .map(comment -> "<comment id=\"" + comment.commentNo() + "\">"
                        + lineRange(comment.startLine(), comment.endLine()) + " " + escape(comment.body())
                        + "</comment>")
                .collect(Collectors.joining(LINE_SEPARATOR)));
    }

    static String reviewSummary(String summary) {
        if (SystemDesignText.normalize(summary).isEmpty()) {
            return SystemDesignSystemMessages.tagged("review_summary", NONE);
        }
        return SystemDesignSystemMessages.tagged("review_summary", escape(summary));
    }

    /**
     * 줄 범위 표시. 한 줄이면 {@code [L23]}, 여러 줄이면 {@code [L41-L45]}다. 줄 번호는 서버가 검사한 정수라 이스케이프할 글자가 없다.
     */
    static String lineRange(int startLine, int endLine) {
        if (startLine == endLine) {
            return "[L" + startLine + "]";
        }
        return "[L" + startLine + "-L" + endLine + "]";
    }

    private static String escape(String value) {
        return SystemDesignUserMessages.escape(value);
    }
}
