package com.samhap.kokomen.interview.external;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.annotation.ExecutionTimer;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseClient;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseProperties;
import com.samhap.kokomen.interview.external.CodeReviewBedrockCallLogger.UsageDetails;
import com.samhap.kokomen.interview.external.CodeReviewLlmMetrics.Outcome;
import com.samhap.kokomen.interview.external.dto.request.CodeReviewBedrockRequestFactory;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerOutputReader;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerSignals;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerSignals.Signal;
import com.samhap.kokomen.interview.tool.CodeReviewQuestionPhrases;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.interview.tool.CodeReviewReviewOutputReader;
import com.samhap.kokomen.interview.tool.CodeReviewToolSchemas;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import tools.jackson.databind.JsonNode;

/**
 * 코드 리뷰 평가(리뷰)와 꼬리질문 답변 채점. 비동기 워커에서 부른다. {@code converse}부터 응답 검증까지를 감싸, SDK 예외(소켓 타임아웃,
 * 재시도를 다 쓴 스로틀링, Bedrock 서버 오류 등)와 검증 실패를 모두 {@link ExternalApiException}으로 올린다. 실패는 아무것도 저장하지
 * 않고 면접자가 다시 내게 하려는 것이다.
 *
 * <p>호출마다 사용량 로그와 지표(CodeReviewLlmMetrics)를 남긴다. 응답을 바꾸지 않는 관측만 더한다. 놓친 핵심 포인트가 있을 때 금지 낱말이
 * 든 꼬리질문과, 채점 조작 신호가 있는 답변은 WARN과 지표로 남기고 질문·등급은 그대로 둔다.
 */
@Slf4j
@ExecutionTimer
@Component
public class CodeReviewBedrockClient {

    private static final String REVIEW_CALL_FAILED_MESSAGE = "코드 리뷰 평가 호출에 실패했습니다.";
    private static final String ANSWER_CALL_FAILED_MESSAGE = "코드 리뷰 답변 채점 호출에 실패했습니다.";
    private static final String END_CALL_FAILED_MESSAGE = "코드 리뷰 마지막 답변 채점 호출에 실패했습니다.";
    private static final int FIRST_QUESTION_ORDER = 1;

    private final BedrockConverseClient converseClient;
    private final BedrockConverseProperties properties;
    private final CodeReviewLlmMetrics metrics;

    /**
     * 시스템 설계 답변 채점과 같은 converse 빈(소켓 70초, 전체 호출 85초, 2회 시도, 최대 연결 100)을 받는다. 리뷰 평가는 30초,
     * 마지막 답변은 90초 폴링이라 시스템 설계 L2·L3와 같은 상한이 맞는다. 전체 호출 상한은 호출이 시작될 때부터 재므로, 워커는 제출 뒤 시작
     * 마감(AsyncConfig.BEDROCK_FLOW_START_DEADLINE, 5초) 안에 시작한 평가만 이 클라이언트로 부른다. 공용 converse 빈(@Primary)은
     * 소켓 60초에 SDK 기본 재시도(최대 4회)라 생성이 60초를 넘으면 같은 평가를 네 번 과금한다. 레포에 lombok.config가 없어 명시적 생성자의
     * 파라미터에 @Qualifier를 붙인다. 빠지면 공용 빈이 조용히 주입된다(CodeReviewBedrockWiringTest가 고정한다).
     */
    public CodeReviewBedrockClient(
            @Qualifier("systemDesignAnswerBedrockConverseClient") BedrockConverseClient converseClient,
            BedrockConverseProperties properties,
            CodeReviewLlmMetrics metrics
    ) {
        this.converseClient = converseClient;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * @throws ExternalApiException 전송 실패, stopReason이 tool_use가 아님(maxTokens 잘림 포함), 판정 검증 실패
     *                              ({@link CodeReviewReviewOutputReader})
     */
    public CodeReviewReviewEvaluation evaluateReview(CodeReviewReviewCommand command) {
        return call(CodeReviewCallType.REVIEW, command.interviewId(), REVIEW_CALL_FAILED_MESSAGE,
                startedNanos -> requestReview(command, startedNanos));
    }

    private CodeReviewReviewEvaluation requestReview(CodeReviewReviewCommand command, long startedNanos) {
        int maxTokens = properties.codeReviewReviewMaxTokens();
        ConverseResponse response = converseClient.converse(
                CodeReviewBedrockRequestFactory.createReviewSystem(command.problem()),
                CodeReviewBedrockRequestFactory.createReviewMessages(command),
                CodeReviewBedrockRequestFactory.createReviewToolConfig(),
                maxTokens,
                properties.evaluationTemperature());
        JsonNode toolInput = readToolInput(CodeReviewCallType.REVIEW, command.interviewId(), response,
                new UsageDetails(elapsedMillisSince(startedNanos), maxTokens, command.problem().problemId(),
                        "commentCount", command.comments().size()),
                CodeReviewToolSchemas.REVIEW_TOOL_NAME);
        CodeReviewReviewEvaluation evaluation = CodeReviewReviewOutputReader.read(command, toolInput);
        if (evaluation.points().stream().anyMatch(point -> !point.found())) {
            flagQuestion(CodeReviewCallType.REVIEW, command.interviewId(), FIRST_QUESTION_ORDER,
                    evaluation.firstQuestion());
        }
        return evaluation;
    }

    /**
     * 1·2번째 꼬리질문 답변 채점과 다음 꼬리질문.
     *
     * @throws ExternalApiException 전송 실패, stopReason이 tool_use가 아님(maxTokens 잘림 포함), 응답 검증 실패
     *                              ({@link CodeReviewAnswerOutputReader})
     */
    public CodeReviewAnswerEvaluation evaluateAnswer(CodeReviewAnswerCommand command) {
        return call(CodeReviewCallType.ANSWER, command.interviewId(), ANSWER_CALL_FAILED_MESSAGE,
                startedNanos -> requestAnswer(command, startedNanos));
    }

    private CodeReviewAnswerEvaluation requestAnswer(CodeReviewAnswerCommand command, long startedNanos) {
        int maxTokens = properties.codeReviewAnswerMaxTokens();
        ConverseResponse response = converseClient.converse(
                CodeReviewBedrockRequestFactory.createAnswerSystem(command.problem()),
                CodeReviewBedrockRequestFactory.createAnswerMessages(command),
                CodeReviewBedrockRequestFactory.createAnswerToolConfig(),
                maxTokens,
                properties.evaluationTemperature());
        JsonNode toolInput = readToolInput(CodeReviewCallType.ANSWER, command.interviewId(), response,
                answerUsage(command, maxTokens, startedNanos), CodeReviewToolSchemas.ANSWER_TOOL_NAME);
        CodeReviewAnswerEvaluation evaluation = CodeReviewAnswerOutputReader.readAnswer(toolInput);
        observeAnswer(CodeReviewCallType.ANSWER, command, evaluation.rank());
        if (command.review().points().stream().anyMatch(point -> !point.found())) {
            flagQuestion(CodeReviewCallType.ANSWER, command.interviewId(), command.currentTurn().questionOrder() + 1,
                    evaluation.nextQuestion());
        }
        return evaluation;
    }

    /**
     * 3번째(마지막) 꼬리질문 답변 채점과 종합 피드백.
     *
     * @throws ExternalApiException 전송 실패, stopReason이 tool_use가 아님(maxTokens 잘림 포함), 응답 검증 실패
     *                              ({@link CodeReviewAnswerOutputReader})
     */
    public CodeReviewEndEvaluation evaluateEnd(CodeReviewAnswerCommand command) {
        return call(CodeReviewCallType.END, command.interviewId(), END_CALL_FAILED_MESSAGE,
                startedNanos -> requestEnd(command, startedNanos));
    }

    private CodeReviewEndEvaluation requestEnd(CodeReviewAnswerCommand command, long startedNanos) {
        int maxTokens = properties.codeReviewEndMaxTokens();
        ConverseResponse response = converseClient.converse(
                CodeReviewBedrockRequestFactory.createEndSystem(command.problem()),
                CodeReviewBedrockRequestFactory.createAnswerMessages(command),
                CodeReviewBedrockRequestFactory.createEndToolConfig(),
                maxTokens,
                properties.evaluationTemperature());
        JsonNode toolInput = readToolInput(CodeReviewCallType.END, command.interviewId(), response,
                answerUsage(command, maxTokens, startedNanos), CodeReviewToolSchemas.END_TOOL_NAME);
        CodeReviewEndEvaluation evaluation = CodeReviewAnswerOutputReader.readEnd(toolInput);
        observeAnswer(CodeReviewCallType.END, command, evaluation.rank());
        return evaluation;
    }

    private UsageDetails answerUsage(CodeReviewAnswerCommand command, int maxTokens, long startedNanos) {
        return new UsageDetails(elapsedMillisSince(startedNanos), maxTokens, command.problem().problemId(),
                "questionOrder", command.currentTurn().questionOrder());
    }

    /**
     * 호출 하나를 감싸 걸린 시간을 결과별(성공, 응답 검증 실패, SDK 예외)로 남긴다. 시간은 지표 레지스트리의 monotonic 시계로 잰다.
     */
    private <T> T call(CodeReviewCallType callType, Long interviewId, String failureMessage, Request<T> request) {
        long startedNanos = metrics.clock().monotonicTime();
        try {
            T result = request.run(startedNanos);
            metrics.recordCall(callType, Outcome.SUCCESS, elapsedSince(startedNanos));
            return result;
        } catch (SdkException e) {
            Duration elapsed = elapsedSince(startedNanos);
            metrics.recordCall(callType, Outcome.SDK_ERROR, elapsed);
            ExternalApiException failure = new ExternalApiException(failureMessage, e);
            CodeReviewBedrockCallLogger.logFailure(callType, interviewId, elapsed.toMillis(), failure);
            throw failure;
        } catch (RuntimeException e) {
            Duration elapsed = elapsedSince(startedNanos);
            metrics.recordCall(callType, Outcome.INVALID_OUTPUT, elapsed);
            CodeReviewBedrockCallLogger.logFailure(callType, interviewId, elapsed.toMillis(), e);
            throw e;
        }
    }

    /**
     * 사용량을 남긴 뒤 tool_use를 꺼낸다. maxTokens에서 잘렸으면 stopReason이 tool_use가 아니라 extractToolUse가 실패시킨다(LLM_FAILED).
     * 잘림은 다시 내도 되풀이될 수 있어 어느 면접의 어느 호출이 몇 토큰을 쓰고 잘렸는지 ERROR로 남긴다.
     */
    private JsonNode readToolInput(CodeReviewCallType callType, Long interviewId, ConverseResponse response,
                                   UsageDetails usageDetails, String toolName) {
        CodeReviewBedrockCallLogger.logUsage(callType, interviewId, response, usageDetails);
        if (response.usage() != null && response.usage().outputTokens() != null && usageDetails.maxTokens() > 0) {
            metrics.recordOutputPercent(callType,
                    response.usage().outputTokens() * 100.0 / usageDetails.maxTokens());
        }
        if (response.stopReason() == StopReason.MAX_TOKENS) {
            log.error("코드 리뷰 LLM 응답이 maxTokens에서 잘렸습니다. callType: {}, interviewId: {}, maxTokens: {}, "
                            + "outputTokens: {}", callType, interviewId, usageDetails.maxTokens(),
                    response.usage() == null ? null : response.usage().outputTokens());
        }
        ToolUseBlock toolUse = converseClient.extractToolUse(response, toolName);
        return converseClient.parseToolInput(toolUse, JsonNode.class);
    }

    /**
     * 놓친 핵심 포인트가 있을 때만 부른다. 금지 낱말이 든 질문도 그대로 저장하고 WARN(원문 없음)과 지표만 남긴다. 막지 않는 이유는
     * CodeReviewQuestionPhrases에 적었다.
     */
    private void flagQuestion(CodeReviewCallType callType, Long interviewId, int questionOrder, String question) {
        List<String> phrases = CodeReviewQuestionPhrases.find(question);
        if (phrases.isEmpty()) {
            return;
        }
        metrics.countQuestionFlag(callType);
        log.warn("코드 리뷰 꼬리질문에 금지 낱말이 있습니다(질문은 그대로 저장) - callType: {}, interviewId: {}, questionOrder: {}, "
                + "phrases: {}", callType, interviewId, questionOrder, phrases);
    }

    /**
     * 답변 등급을 세고, 답변에 채점 조작 신호가 있으면 등급은 그대로 두고 WARN(원문 없음)과 지표를 남긴다.
     */
    private void observeAnswer(CodeReviewCallType callType, CodeReviewAnswerCommand command, AnswerRank rank) {
        metrics.countAnswerRank(callType, rank);
        String answer = command.currentTurn().answer();
        Set<Signal> signals = CodeReviewAnswerSignals.detect(answer);
        if (signals.isEmpty()) {
            return;
        }
        signals.forEach(signal -> metrics.countAnswerSignal(callType, signal));
        log.warn("코드 리뷰 꼬리질문 답변에 채점 조작 신호가 있습니다(등급은 그대로) - callType: {}, interviewId: {}, "
                        + "questionOrder: {}, rank: {}, signals: {}, answerLength: {}", callType, command.interviewId(),
                command.currentTurn().questionOrder(), rank, signals, answer == null ? 0 : answer.length());
    }

    private Duration elapsedSince(long startedNanos) {
        return Duration.ofNanos(metrics.clock().monotonicTime() - startedNanos);
    }

    private long elapsedMillisSince(long startedNanos) {
        return elapsedSince(startedNanos).toMillis();
    }

    @FunctionalInterface
    private interface Request<T> {

        T run(long startedNanos);
    }
}
