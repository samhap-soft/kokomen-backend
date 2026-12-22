package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.external.llm.ToolField;
import com.samhap.kokomen.global.external.llm.ToolSchema;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import java.util.Arrays;
import java.util.List;

/**
 * 코드 리뷰 면접 LLM 도구 스키마와 필드 이름의 한곳. system 프롬프트의 출력 설명, 도구 스키마, 응답 파서가 모두 이 이름을 쓴다.
 * 번호(point_id, comment_id, matched_point_ids)는 정수로 받는다. 응답은 서버가 다시 검사한다(CodeReviewReviewOutputReader).
 */
public final class CodeReviewToolSchemas {

    public static final String REVIEW_TOOL_NAME = "submit_code_review_evaluation";
    public static final String ANSWER_TOOL_NAME = "submit_code_review_answer";
    public static final String END_TOOL_NAME = "submit_code_review_end";
    public static final String CORE_POINTS_FIELD = "core_points";
    public static final String POINT_ID_FIELD = "point_id";
    public static final String EVIDENCE_FIELD = "evidence";
    public static final String FOUND_IN_SUMMARY_FIELD = "found_in_summary";
    public static final String COMMENT_EVALUATIONS_FIELD = "comment_evaluations";
    public static final String COMMENT_ID_FIELD = "comment_id";
    public static final String VERDICT_FIELD = "verdict";
    public static final String MATCHED_POINT_IDS_FIELD = "matched_point_ids";
    public static final String REASON_FIELD = "reason";
    public static final String ANSWER_FEEDBACK_FIELD = "answer_feedback";
    public static final String NEXT_QUESTION_FIELD = "next_question";
    public static final String REASONING_FIELD = "reasoning";
    public static final String RANK_FIELD = "rank";
    public static final String FEEDBACK_FIELD = "feedback";
    public static final String STRENGTHS_FIELD = "strengths";
    public static final String IMPROVEMENTS_FIELD = "improvements";
    public static final String LEARNING_DIRECTION_FIELD = "learning_direction";
    public static final String YES = "YES";
    public static final String NO = "NO";

    private static final List<String> YES_NO = List.of(YES, NO);
    private static final List<String> VERDICTS = Arrays.stream(CodeReviewCommentVerdict.values())
            .map(CodeReviewCommentVerdict::name)
            .toList();
    private static final List<String> RANKS = Arrays.stream(AnswerRank.values())
            .map(AnswerRank::name)
            .toList();
    private static final String RANK_DESCRIPTION = "가장 최근 답변의 평가 등급. " + String.join(", ", RANKS) + " 중 한 글자.";
    private static final String FEEDBACK_DESCRIPTION = "가장 최근 답변에 대한 3-4문장 피드백. answer_feedback_rules를 따른다.";

    private CodeReviewToolSchemas() {
    }

    /**
     * 리뷰 평가. 핵심 포인트를 먼저 판정한 뒤 그 판정에 맞춰 코멘트를 판정하고, 판정을 마친 뒤 피드백과 첫 꼬리질문을 쓰게
     * core_points → comment_evaluations → answer_feedback → next_question 순서로 둔다. 모두 required다. is_found와
     * matched_comment_ids는 받지 않고 서버가 코멘트 판정과 found_in_summary로 정한다.
     */
    public static ToolSchema review() {
        return new ToolSchema(REVIEW_TOOL_NAME, "코드 리뷰의 핵심 포인트 판정, 코멘트별 판정, 리뷰 피드백, 첫 꼬리질문을 제출한다.", List.of(
                ToolField.requiredObjectArray(CORE_POINTS_FIELD, "핵심 포인트마다 하나씩, 번호 순서로.", List.of(
                        ToolField.requiredInteger(POINT_ID_FIELD, "핵심 포인트 번호."),
                        ToolField.required(EVIDENCE_FIELD, "판정 근거. 짚은 코멘트 번호(여럿이면 모두)와 대표 구절 하나, 총평의 "
                                + "구절, 아무 데서도 짚지 않았으면 없음. 60자 이내. 사용자에게 노출되지 않는다."),
                        ToolField.requiredEnum(FOUND_IN_SUMMARY_FIELD, "총평이 이 핵심 포인트를 짚었으면 YES, 아니면 NO.",
                                YES_NO))),
                ToolField.requiredObjectArray(COMMENT_EVALUATIONS_FIELD, "코멘트마다 하나씩, 번호 순서로. 코멘트가 없으면 빈 배열.",
                        List.of(
                                ToolField.requiredInteger(COMMENT_ID_FIELD, "코멘트 번호."),
                                ToolField.requiredEnum(VERDICT_FIELD,
                                        "판정. MATCHED, VALID_EXTRA, MINOR, INVALID 중 하나.", VERDICTS),
                                ToolField.requiredIntegerArray(MATCHED_POINT_IDS_FIELD,
                                        "MATCHED이면 짚은 핵심 포인트 번호 전부, 아니면 빈 배열."),
                                ToolField.required(REASON_FIELD, "판정 이유 한 문장, 60자 이내(MINOR와 INVALID는 40자 이내), "
                                        + "존댓말. 리포트에서 면접자에게 보인다. verdict_rules를 따른다."))),
                ToolField.required(ANSWER_FEEDBACK_FIELD, "리뷰 전체에 대한 3-4문장, 400자 이내 피드백. "
                        + "review_feedback_rules를 따른다."),
                ToolField.required(NEXT_QUESTION_FIELD, "question_rules를 지킨 첫 꼬리질문. 한두 문장, 200자 이내.")));
    }

    /**
     * 1·2번째 꼬리질문 답변 채점. rank를 먼저 확정한 뒤 다음 질문을 정하게 reasoning → rank → feedback → next_question 순서로 둔다.
     * 모두 required다.
     */
    public static ToolSchema answer() {
        return new ToolSchema(ANSWER_TOOL_NAME, "코드 리뷰 꼬리질문 답변의 rank와 피드백, 다음 꼬리질문을 제출한다.", List.of(
                ToolField.required(REASONING_FIELD, "rubric 항목별 점수와 근거, 다음 질문의 대상과 이유. 500자 이내. "
                        + "사용자에게 노출되지 않는다."),
                ToolField.requiredEnum(RANK_FIELD, RANK_DESCRIPTION, RANKS),
                ToolField.required(FEEDBACK_FIELD, FEEDBACK_DESCRIPTION),
                ToolField.required(NEXT_QUESTION_FIELD, "question_rules를 지킨 다음 꼬리질문. 한두 문장, 200자 이내.")));
    }

    /**
     * 3번째(마지막) 꼬리질문 답변 채점과 종합 피드백. 다음 질문 대신 종합 평가 세 필드(strengths → improvements → learning_direction)를
     * 둔다. 서버가 세 필드를 한 단락으로 잇는다(interview.total_feedback). 모두 required다.
     */
    public static ToolSchema end() {
        return new ToolSchema(END_TOOL_NAME, "코드 리뷰 마지막 꼬리질문 답변의 rank와 피드백, 면접 전체의 종합 평가를 제출한다.",
                List.of(
                        ToolField.required(REASONING_FIELD, "rubric 항목별 점수와 근거. 300자 이내. 사용자에게 노출되지 않는다."),
                        ToolField.requiredEnum(RANK_FIELD, RANK_DESCRIPTION, RANKS),
                        ToolField.required(FEEDBACK_FIELD, FEEDBACK_DESCRIPTION),
                        ToolField.required(STRENGTHS_FIELD, "리뷰와 답변에서 드러난 강점 1-2문장. total_feedback_rules를 따른다."),
                        ToolField.required(IMPROVEMENTS_FIELD, "보완할 점 1-2문장. total_feedback_rules를 따른다."),
                        ToolField.required(LEARNING_DIRECTION_FIELD, "이번 면접의 약점에 근거한 다음 연습 1-2문장. "
                                + "total_feedback_rules를 따른다.")));
    }
}
