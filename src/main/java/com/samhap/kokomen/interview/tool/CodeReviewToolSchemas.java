package com.samhap.kokomen.interview.tool;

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
    public static final String YES = "YES";
    public static final String NO = "NO";

    private static final List<String> YES_NO = List.of(YES, NO);
    private static final List<String> VERDICTS = Arrays.stream(CodeReviewCommentVerdict.values())
            .map(CodeReviewCommentVerdict::name)
            .toList();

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
}
