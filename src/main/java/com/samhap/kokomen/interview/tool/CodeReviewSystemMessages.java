package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.tool.CodeReviewProblemContext.CorePoint;
import java.util.stream.Collectors;

/**
 * 코드 리뷰 면접 LLM 호출의 system 프롬프트. system 블록에는 문제마다 정해진 값(PR, 난이도 코멘트, 핵심 포인트)만 넣어 같은 호출 종류 ×
 * 같은 문제면 글자 그대로 같고 캐시 프리픽스를 함께 쓴다. 면접마다 다른 값(리뷰, 답변)은 user 메시지에만 넣는다. 블록 이음은 시스템 설계와
 * 같은 규칙(앞뒤 줄바꿈을 지우고 빈 줄 하나로 잇고, 끝에 줄바꿈을 붙이지 않음)이다.
 *
 * <p>시드 문장이라도 코드에는 {@code <}·{@code >}가 흔하므로 PR·핵심 포인트·난이도 코멘트를 모두 이스케이프해 태그 구조가 흔들리지 않게 한다.
 */
public final class CodeReviewSystemMessages {

    private static final String LINE_SEPARATOR = "\n";
    private static final String NO_LINE_RANGE = "줄 없음";

    private CodeReviewSystemMessages() {
    }

    /**
     * 리뷰 평가. 핵심 포인트 판정, 코멘트별 판정, 리뷰 피드백, 첫 꼬리질문을 한 번에 만든다.
     */
    public static String review(CodeReviewProblemContext problem) {
        return SystemDesignSystemMessages.joinBlocks(
                SystemDesignSystemMessages.tagged("role", CodeReviewPromptFragments.PERSONA),
                CodeReviewPromptFragments.REVIEW_TASK,
                CodeReviewPromptFragments.SECURITY_RULES,
                pullRequest(problem),
                difficultyStandard(problem),
                corePoints(problem),
                CodeReviewPromptFragments.VERDICT_RULES,
                CodeReviewPromptFragments.REVIEW_FEEDBACK_RULES,
                CodeReviewPromptFragments.QUESTION_RULES,
                CodeReviewPromptFragments.REVIEW_OUTPUT);
    }

    /**
     * 1·2번째 꼬리질문 답변 채점과 다음 꼬리질문. 채점 기준(rubric)과 등급표는 기존 면접·시스템 설계와 같은 6점·A~F이고, 다음 질문은
     * 리뷰 평가와 같은 question_rules를 따른다.
     */
    public static String answer(CodeReviewProblemContext problem) {
        return SystemDesignSystemMessages.joinBlocks(
                SystemDesignSystemMessages.tagged("role", CodeReviewPromptFragments.PERSONA),
                CodeReviewPromptFragments.ANSWER_TASK,
                CodeReviewPromptFragments.SECURITY_RULES,
                CodeReviewPromptFragments.ANSWER_SECURITY_RULES,
                pullRequest(problem),
                difficultyStandard(problem),
                corePoints(problem),
                CodeReviewPromptFragments.RUBRIC,
                InterviewPromptFragments.CALIBRATION_NOTE,
                CodeReviewPromptFragments.RUBRIC_EXAMPLES,
                InterviewPromptFragments.RANK_MAPPING,
                InterviewPromptFragments.INDEPENDENCE_PRINCIPLE,
                CodeReviewPromptFragments.ANSWER_FEEDBACK_RULES,
                CodeReviewPromptFragments.QUESTION_RULES,
                CodeReviewPromptFragments.ANSWER_OUTPUT);
    }

    /**
     * 3번째(마지막) 꼬리질문 답변 채점과 종합 평가. 답변 채점과 같은 조각에서 task·output이 바뀌고, 다음 질문 규칙 대신 종합 평가 규칙이
     * 들어간다.
     */
    public static String end(CodeReviewProblemContext problem) {
        return SystemDesignSystemMessages.joinBlocks(
                SystemDesignSystemMessages.tagged("role", CodeReviewPromptFragments.PERSONA),
                CodeReviewPromptFragments.END_TASK,
                CodeReviewPromptFragments.SECURITY_RULES,
                CodeReviewPromptFragments.ANSWER_SECURITY_RULES,
                pullRequest(problem),
                difficultyStandard(problem),
                corePoints(problem),
                CodeReviewPromptFragments.RUBRIC,
                InterviewPromptFragments.CALIBRATION_NOTE,
                CodeReviewPromptFragments.RUBRIC_EXAMPLES,
                InterviewPromptFragments.RANK_MAPPING,
                InterviewPromptFragments.INDEPENDENCE_PRINCIPLE,
                CodeReviewPromptFragments.ANSWER_FEEDBACK_RULES,
                CodeReviewPromptFragments.TOTAL_FEEDBACK_RULES,
                CodeReviewPromptFragments.END_OUTPUT);
    }

    static String pullRequest(CodeReviewProblemContext problem) {
        return SystemDesignSystemMessages.tagged("pull_request",
                "제목: " + escape(problem.title()) + LINE_SEPARATOR
                        + "파일: " + escape(problem.fileName()) + " (" + problem.language().name() + ")" + LINE_SEPARATOR
                        + "설명:" + LINE_SEPARATOR + escape(problem.description()) + LINE_SEPARATOR
                        + SystemDesignSystemMessages.tagged("code", numberedCode(problem.sourceCode())));
    }

    /**
     * 코드 줄마다 줄 번호를 붙인다. 번호는 프론트와 같은 {@code split("\n")} 순서이고 줄 수 자릿수에 맞춰 오른쪽 정렬한다(` 1| ...`).
     * 빈 줄은 줄 번호와 {@code |}만 둔다(끝 공백을 남기지 않는다).
     */
    static String numberedCode(String sourceCode) {
        String[] lines = sourceCode.split(LINE_SEPARATOR, -1);
        String numberFormat = "%" + String.valueOf(lines.length).length() + "d|";
        StringBuilder numbered = new StringBuilder();
        for (int index = 0; index < lines.length; index++) {
            if (index > 0) {
                numbered.append(LINE_SEPARATOR);
            }
            numbered.append(numberFormat.formatted(index + 1));
            if (!lines[index].isEmpty()) {
                numbered.append(' ').append(escape(lines[index]));
            }
        }
        return numbered.toString();
    }

    static String difficultyStandard(CodeReviewProblemContext problem) {
        return CodeReviewPromptFragments.DIFFICULTY_STANDARD_TEMPLATE.replace(
                CodeReviewPromptFragments.DIFFICULTY_COMMENT_PLACEHOLDER, escape(problem.difficultyComment()));
    }

    static String corePoints(CodeReviewProblemContext problem) {
        return SystemDesignSystemMessages.tagged("core_points", CodeReviewPromptFragments.CORE_POINTS_HEADING
                + LINE_SEPARATOR + problem.corePoints().stream()
                .map(point -> "- " + point.pointNo() + " | " + point.kind().name() + " | " + lineLabel(point)
                        + " | " + escape(point.description()))
                .collect(Collectors.joining(LINE_SEPARATOR)));
    }

    private static String lineLabel(CorePoint point) {
        if (point.startLine() == null || point.endLine() == null) {
            return NO_LINE_RANGE;
        }
        return CodeReviewUserMessages.lineRange(point.startLine(), point.endLine());
    }

    private static String escape(String value) {
        return SystemDesignUserMessages.escape(value);
    }
}
