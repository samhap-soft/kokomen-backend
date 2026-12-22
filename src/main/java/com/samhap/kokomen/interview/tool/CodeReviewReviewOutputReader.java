package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.CommentResult;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.PointResult;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

/**
 * 리뷰 평가 도구 입력을 검사해 {@link CodeReviewReviewEvaluation}으로 바꾼다. 어기면 응답 전체를 실패({@link ExternalApiException})로 보고,
 * 워커가 아무것도 저장·차감하지 않고 LLM_FAILED로 끝낸다. 면접자는 같은 리뷰를 다시 낸다.
 *
 * <ul>
 *     <li>핵심 포인트와 코멘트마다 판정이 정확히 하나여야 한다. 빠지거나 겹치거나 모르는 번호면 실패다.</li>
 *     <li>verdict는 네 가지 이름 그대로(대소문자 구분)여야 한다. 도구 스키마의 enum은 모델에 대한 지시일 뿐이라 다시 본다.</li>
 *     <li>MATCHED의 matched_point_ids에 모르는 번호가 있으면 실패다. 겹친 번호는 하나로 줄이고 오름차순으로 둔다.</li>
 *     <li>MATCHED가 아니면 matched_point_ids를 값과 상관없이 비운다(보정, WARN 한 줄).</li>
 *     <li>MATCHED인데 matched_point_ids가 비면 MINOR로 바꾼다(보정, WARN 한 줄). 핵심 포인트에 묶지 못한 판정이라 등급의
 *     가산점(유효한 추가 지적 2개 이상이면 한 단계 위)과 하나도 못 찾았을 때의 D/F 구분에 넣지 않도록 보수적으로 본다. 응답 전체를
 *     버리면 같은 리뷰를 다시 내도 다시 실패할 수 있다(실제 모델 점검의 코멘트 30개 리뷰). 판정 이유는 LLM이 쓴 그대로 둔다.</li>
 *     <li>총평이 비었는데 found_in_summary가 YES면 실패다.</li>
 *     <li>reason·answer_feedback·next_question이 비면 실패이고, next_question이 질문 컬럼 한도를 넘어도 실패다.</li>
 * </ul>
 *
 * <p>핵심 포인트를 짚었는지(is_found)와 짚은 코멘트 번호(matched_comment_ids)는 LLM에게 따로 받지 않고 코멘트 판정과 found_in_summary로
 * 정한다: 그 포인트를 짚은 MATCHED 코멘트가 있거나 총평에서 짚었으면 찾은 것이다. 같은 사실을 두 번 받으면 서로 어긋날 자리만 는다.
 * 번호는 정수 값의 숫자나 숫자만 있는 문자열을 받는다.
 */
@Slf4j
public final class CodeReviewReviewOutputReader {

    private static final String MISSING_VALUE = "없음";
    private static final int MAX_RECEIVED_VALUE_LENGTH = 20;
    private static final Pattern DIGITS = Pattern.compile("\\d{1,9}");
    private static final List<String> VERDICT_NAMES = Arrays.stream(CodeReviewCommentVerdict.values())
            .map(CodeReviewCommentVerdict::name)
            .toList();

    private CodeReviewReviewOutputReader() {
    }

    public static CodeReviewReviewEvaluation read(CodeReviewReviewCommand command, JsonNode toolInput) {
        Map<Integer, Boolean> foundInSummaryByPointNo = readCorePoints(command, toolInput);
        List<CommentResult> comments = readCommentEvaluations(command, toolInput);
        List<PointResult> points = command.problem().corePointNos().stream()
                .map(pointNo -> toPointResult(pointNo, foundInSummaryByPointNo.get(pointNo), comments))
                .toList();
        String feedback = requiredText(toolInput, CodeReviewToolSchemas.ANSWER_FEEDBACK_FIELD);
        String firstQuestion = requiredText(toolInput, CodeReviewToolSchemas.NEXT_QUESTION_FIELD);
        if (firstQuestion.length() > CodeReviewQuestion.MAX_CONTENT_LENGTH) {
            throw new ExternalApiException("코드 리뷰 평가의 next_question이 너무 깁니다. length=" + firstQuestion.length());
        }
        return new CodeReviewReviewEvaluation(points, comments, feedback, firstQuestion);
    }

    // 핵심 포인트 번호 → 총평에서 짚었는지. 문제의 번호가 빠짐·겹침 없이 하나씩 있어야 한다.
    private static Map<Integer, Boolean> readCorePoints(CodeReviewReviewCommand command, JsonNode toolInput) {
        List<Integer> pointNos = command.problem().corePointNos();
        boolean summaryBlank = SystemDesignText.normalize(command.summary()).isEmpty();
        Map<Integer, Boolean> foundInSummaryByPointNo = new LinkedHashMap<>();
        for (JsonNode element : requiredArray(toolInput, CodeReviewToolSchemas.CORE_POINTS_FIELD)) {
            int pointNo = requiredInteger(element, CodeReviewToolSchemas.POINT_ID_FIELD);
            if (!pointNos.contains(pointNo) || foundInSummaryByPointNo.containsKey(pointNo)) {
                throw new ExternalApiException("코드 리뷰 평가의 core_points에 모르는 번호나 겹친 번호가 있습니다. point_id="
                        + pointNo);
            }
            boolean foundInSummary = readYesNo(element, CodeReviewToolSchemas.FOUND_IN_SUMMARY_FIELD);
            if (foundInSummary && summaryBlank) {
                throw new ExternalApiException("코드 리뷰 평가가 비어 있는 총평에서 핵심 포인트를 찾았다고 했습니다. point_id="
                        + pointNo);
            }
            foundInSummaryByPointNo.put(pointNo, foundInSummary);
        }
        if (foundInSummaryByPointNo.size() != pointNos.size()) {
            throw new ExternalApiException("코드 리뷰 평가의 core_points에 빠진 핵심 포인트가 있습니다. expected=" + pointNos
                    + ", received=" + foundInSummaryByPointNo.keySet());
        }
        return foundInSummaryByPointNo;
    }

    // 코멘트 번호 순서로 돌려준다. 제출한 코멘트 번호가 빠짐·겹침 없이 하나씩 있어야 한다.
    private static List<CommentResult> readCommentEvaluations(CodeReviewReviewCommand command, JsonNode toolInput) {
        List<Integer> commentNos = command.commentNos();
        List<Integer> pointNos = command.problem().corePointNos();
        Map<Integer, CommentResult> resultByCommentNo = new LinkedHashMap<>();
        for (JsonNode element : requiredArray(toolInput, CodeReviewToolSchemas.COMMENT_EVALUATIONS_FIELD)) {
            int commentNo = requiredInteger(element, CodeReviewToolSchemas.COMMENT_ID_FIELD);
            if (!commentNos.contains(commentNo) || resultByCommentNo.containsKey(commentNo)) {
                throw new ExternalApiException("코드 리뷰 평가의 comment_evaluations에 모르는 번호나 겹친 번호가 있습니다. "
                        + "comment_id=" + commentNo);
            }
            resultByCommentNo.put(commentNo, readCommentResult(command.interviewId(), commentNo, element, pointNos));
        }
        if (resultByCommentNo.size() != commentNos.size()) {
            throw new ExternalApiException("코드 리뷰 평가의 comment_evaluations에 빠진 코멘트가 있습니다. expected="
                    + commentNos + ", received=" + resultByCommentNo.keySet());
        }
        return commentNos.stream()
                .map(resultByCommentNo::get)
                .toList();
    }

    // MATCHED가 아닌 코멘트의 번호는 서버가 버리므로 값을 검사하지 않고 비운다(배열이어야 하는 것만 본다).
    private static CommentResult readCommentResult(Long interviewId, int commentNo, JsonNode element,
                                                   List<Integer> pointNos) {
        CodeReviewCommentVerdict verdict = readVerdict(element);
        if (verdict != CodeReviewCommentVerdict.MATCHED) {
            List<JsonNode> received = requiredArray(element, CodeReviewToolSchemas.MATCHED_POINT_IDS_FIELD);
            String reason = requiredText(element, CodeReviewToolSchemas.REASON_FIELD);
            if (!received.isEmpty()) {
                log.warn("코드 리뷰 코멘트 판정이 MATCHED가 아닌데 핵심 포인트 번호가 있어 비웁니다. interviewId: {}, commentNo: {}, "
                        + "verdict: {}, matchedPointIds: {}", interviewId, commentNo, verdict,
                        SystemDesignText.truncate(received.toString(), MAX_RECEIVED_VALUE_LENGTH));
            }
            return new CommentResult(commentNo, verdict, List.of(), reason);
        }
        List<Integer> matchedPointNos = readMatchedPointNos(element, pointNos);
        String reason = requiredText(element, CodeReviewToolSchemas.REASON_FIELD);
        if (matchedPointNos.isEmpty()) {
            log.warn("코드 리뷰 코멘트 판정이 MATCHED인데 핵심 포인트 번호가 없어 MINOR로 바꿉니다. interviewId: {}, "
                    + "commentNo: {}", interviewId, commentNo);
            return new CommentResult(commentNo, CodeReviewCommentVerdict.MINOR, List.of(), reason);
        }
        return new CommentResult(commentNo, verdict, matchedPointNos, reason);
    }

    private static CodeReviewCommentVerdict readVerdict(JsonNode element) {
        String verdict = rawTextOrNull(element, CodeReviewToolSchemas.VERDICT_FIELD);
        if (verdict == null || !VERDICT_NAMES.contains(verdict)) {
            throw new ExternalApiException("코드 리뷰 평가의 verdict가 없거나 잘못됐습니다. verdict="
                    + received(element, CodeReviewToolSchemas.VERDICT_FIELD));
        }
        return CodeReviewCommentVerdict.valueOf(verdict);
    }

    private static List<Integer> readMatchedPointNos(JsonNode element, List<Integer> pointNos) {
        Set<Integer> matched = new TreeSet<>();
        for (JsonNode pointId : requiredArray(element, CodeReviewToolSchemas.MATCHED_POINT_IDS_FIELD)) {
            int pointNo = toInteger(pointId, CodeReviewToolSchemas.MATCHED_POINT_IDS_FIELD);
            if (!pointNos.contains(pointNo)) {
                throw new ExternalApiException("코드 리뷰 평가의 matched_point_ids에 모르는 번호가 있습니다. point_id="
                        + pointNo);
            }
            matched.add(pointNo);
        }
        return List.copyOf(matched);
    }

    private static PointResult toPointResult(int pointNo, boolean foundInSummary, List<CommentResult> comments) {
        List<Integer> matchedCommentNos = comments.stream()
                .filter(comment -> comment.matchedPointNos().contains(pointNo))
                .map(CommentResult::commentNo)
                .sorted()
                .toList();
        return new PointResult(pointNo, !matchedCommentNos.isEmpty() || foundInSummary, matchedCommentNos);
    }

    private static boolean readYesNo(JsonNode element, String fieldName) {
        String value = rawTextOrNull(element, fieldName);
        if (CodeReviewToolSchemas.YES.equals(value)) {
            return true;
        }
        if (CodeReviewToolSchemas.NO.equals(value)) {
            return false;
        }
        throw new ExternalApiException("코드 리뷰 평가의 " + fieldName + "가 YES/NO가 아닙니다. value="
                + received(element, fieldName));
    }

    private static List<JsonNode> requiredArray(JsonNode node, String fieldName) {
        JsonNode value = node == null ? null : node.get(fieldName);
        if (value == null || !value.isArray()) {
            throw new ExternalApiException("코드 리뷰 평가의 " + fieldName + "가 없거나 배열이 아닙니다. value="
                    + received(node, fieldName));
        }
        List<JsonNode> elements = new ArrayList<>();
        value.forEach(elements::add);
        return elements;
    }

    private static int requiredInteger(JsonNode element, String fieldName) {
        if (element == null || !element.isObject()) {
            throw new ExternalApiException("코드 리뷰 평가의 배열 원소가 객체가 아닙니다. field=" + fieldName);
        }
        return toInteger(element.get(fieldName), fieldName);
    }

    // 정수 값의 숫자(1, 1.0)나 숫자만 있는 문자열("1")을 받는다. 그 밖(1.5, "1번", 없음)은 실패다.
    private static int toInteger(JsonNode value, String fieldName) {
        if (value != null && value.isNumber()) {
            BigDecimal number = value.decimalValue();
            if (number.stripTrailingZeros().scale() <= 0) {
                try {
                    return number.intValueExact();
                } catch (ArithmeticException e) {
                    throw invalidInteger(fieldName, value);
                }
            }
        }
        if (value != null && value.isString() && DIGITS.matcher(value.stringValue().trim()).matches()) {
            return Integer.parseInt(value.stringValue().trim());
        }
        throw invalidInteger(fieldName, value);
    }

    private static ExternalApiException invalidInteger(String fieldName, JsonNode value) {
        return new ExternalApiException("코드 리뷰 평가의 " + fieldName + "가 정수가 아닙니다. value="
                + (value == null ? MISSING_VALUE
                : SystemDesignText.truncate(value.toString(), MAX_RECEIVED_VALUE_LENGTH)));
    }

    // LLM 텍스트 출력. 엔티티를 원래 문자로 되돌리고 앞뒤 공백을 지운다. 비었으면 실패다.
    static String requiredText(JsonNode node, String fieldName) {
        String text = SystemDesignText.normalize(SystemDesignUserMessages.unescape(rawTextOrNull(node, fieldName)));
        if (text.isEmpty()) {
            throw new ExternalApiException("코드 리뷰 평가의 " + fieldName + "가 비었습니다. value=" + received(node, fieldName));
        }
        return text;
    }

    private static String rawTextOrNull(JsonNode node, String fieldName) {
        JsonNode value = node == null ? null : node.get(fieldName);
        if (value == null || !value.isString()) {
            return null;
        }
        return value.stringValue();
    }

    // 실패 원인(없음, 다른 타입, 다른 값)을 가릴 수 있게 받은 값을 JSON 표현으로 짧게 남긴다. LLM 출력을 길게 남기지 않는다.
    private static String received(JsonNode node, String fieldName) {
        JsonNode value = node == null ? null : node.get(fieldName);
        if (value == null) {
            return MISSING_VALUE;
        }
        return SystemDesignText.truncate(value.toString(), MAX_RECEIVED_VALUE_LENGTH);
    }
}
