package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.external.dto.response.TotalFeedbackResponse;
import java.util.Arrays;
import tools.jackson.databind.JsonNode;

/**
 * 꼬리질문 답변 채점 도구 입력을 검사한다. 어기면 응답 전체를 실패({@link ExternalApiException})로 보고, 워커가 답변을 저장·차감하지 않고
 * LLM_FAILED로 끝낸다. 면접자는 같은 답변을 다시 낸다(프론트가 초안을 들고 있다).
 *
 * <ul>
 *     <li>rank는 A~F(AnswerRank 이름) 그대로(대소문자 구분)여야 한다. 도구 스키마의 enum은 모델에 대한 지시일 뿐이라 다시 본다.</li>
 *     <li>feedback과 next_question이 비면 실패이고, next_question이 질문 컬럼 한도를 넘어도 실패다.</li>
 *     <li>종합 평가 세 필드는 기존 면접의 종합 피드백과 같은 규칙(TotalFeedbackResponse)으로 한 단락으로 잇는다. 모두 비면 실패이고,
 *     interview.total_feedback 한도를 넘으면 자른다.</li>
 * </ul>
 */
public final class CodeReviewAnswerOutputReader {

    private static final int MAX_RECEIVED_VALUE_LENGTH = 20;

    private CodeReviewAnswerOutputReader() {
    }

    public static CodeReviewAnswerEvaluation readAnswer(JsonNode toolInput) {
        AnswerRank rank = readRank(toolInput);
        String feedback = CodeReviewReviewOutputReader.requiredText(toolInput, CodeReviewToolSchemas.FEEDBACK_FIELD);
        String nextQuestion = CodeReviewReviewOutputReader.requiredText(toolInput,
                CodeReviewToolSchemas.NEXT_QUESTION_FIELD);
        if (nextQuestion.length() > CodeReviewQuestion.MAX_CONTENT_LENGTH) {
            throw new ExternalApiException("코드 리뷰 답변 채점의 next_question이 너무 깁니다. length=" + nextQuestion.length());
        }
        return new CodeReviewAnswerEvaluation(rank, feedback, nextQuestion);
    }

    public static CodeReviewEndEvaluation readEnd(JsonNode toolInput) {
        AnswerRank rank = readRank(toolInput);
        String feedback = CodeReviewReviewOutputReader.requiredText(toolInput, CodeReviewToolSchemas.FEEDBACK_FIELD);
        return new CodeReviewEndEvaluation(rank, feedback, readTotalFeedback(toolInput));
    }

    private static AnswerRank readRank(JsonNode toolInput) {
        JsonNode rank = toolInput == null ? null : toolInput.get(CodeReviewToolSchemas.RANK_FIELD);
        String value = rank != null && rank.isString() ? rank.stringValue() : null;
        return Arrays.stream(AnswerRank.values())
                .filter(answerRank -> answerRank.name().equals(value))
                .findFirst()
                .orElseThrow(() -> new ExternalApiException("코드 리뷰 답변 채점의 rank가 없거나 A~F가 아닙니다. rank="
                        + (rank == null ? "없음"
                        : SystemDesignText.truncate(rank.toString(), MAX_RECEIVED_VALUE_LENGTH))));
    }

    private static String readTotalFeedback(JsonNode toolInput) {
        String totalFeedback = new TotalFeedbackResponse(
                textOrEmpty(toolInput, CodeReviewToolSchemas.STRENGTHS_FIELD),
                textOrEmpty(toolInput, CodeReviewToolSchemas.IMPROVEMENTS_FIELD),
                textOrEmpty(toolInput, CodeReviewToolSchemas.LEARNING_DIRECTION_FIELD)).composeTotalFeedback();
        if (SystemDesignText.normalize(totalFeedback).isEmpty()) {
            throw new ExternalApiException("코드 리뷰 마지막 답변 채점의 종합 피드백이 비었습니다.");
        }
        return SystemDesignText.truncate(totalFeedback, Interview.MAX_TOTAL_FEEDBACK_LENGTH);
    }

    // 빈 값을 허용하는 LLM 텍스트(종합 평가의 한 필드). 엔티티를 원래 문자로 되돌리고 앞뒤 공백을 지운다.
    private static String textOrEmpty(JsonNode toolInput, String fieldName) {
        JsonNode value = toolInput == null ? null : toolInput.get(fieldName);
        if (value == null || !value.isString()) {
            return "";
        }
        return SystemDesignText.normalize(SystemDesignUserMessages.unescape(value.stringValue()));
    }
}
