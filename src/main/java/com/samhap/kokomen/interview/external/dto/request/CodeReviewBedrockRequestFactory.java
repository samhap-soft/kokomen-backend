package com.samhap.kokomen.interview.external.dto.request;

import com.samhap.kokomen.global.external.bedrock.BedrockToolSchemaRenderer;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.interview.tool.CodeReviewSystemMessages;
import com.samhap.kokomen.interview.tool.CodeReviewToolSchemas;
import com.samhap.kokomen.interview.tool.CodeReviewUserMessages;
import java.util.List;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;

/**
 * 코드 리뷰 면접 Bedrock 요청의 조립. 시스템 설계와 같이 system 블록 하나와 user 메시지 하나이고, 도구 하나를 toolChoice로 강제한다.
 * system 블록 끝의 cachePoint는 BedrockConverseClient가 붙인다.
 */
public final class CodeReviewBedrockRequestFactory {

    private CodeReviewBedrockRequestFactory() {
    }

    public static List<SystemContentBlock> createReviewSystem(CodeReviewProblemContext problem) {
        return List.of(SystemContentBlock.builder()
                .text(CodeReviewSystemMessages.review(problem))
                .build());
    }

    public static List<Message> createReviewMessages(CodeReviewReviewCommand command) {
        return List.of(userMessage(CodeReviewUserMessages.review(command)));
    }

    public static ToolConfiguration createReviewToolConfig() {
        return BedrockToolSchemaRenderer.render(CodeReviewToolSchemas.review());
    }

    public static List<SystemContentBlock> createAnswerSystem(CodeReviewProblemContext problem) {
        return List.of(SystemContentBlock.builder()
                .text(CodeReviewSystemMessages.answer(problem))
                .build());
    }

    public static List<SystemContentBlock> createEndSystem(CodeReviewProblemContext problem) {
        return List.of(SystemContentBlock.builder()
                .text(CodeReviewSystemMessages.end(problem))
                .build());
    }

    // 1~3번째 답변이 같은 모양의 user 메시지를 쓴다.
    public static List<Message> createAnswerMessages(CodeReviewAnswerCommand command) {
        return List.of(userMessage(CodeReviewUserMessages.answer(command)));
    }

    public static ToolConfiguration createAnswerToolConfig() {
        return BedrockToolSchemaRenderer.render(CodeReviewToolSchemas.answer());
    }

    public static ToolConfiguration createEndToolConfig() {
        return BedrockToolSchemaRenderer.render(CodeReviewToolSchemas.end());
    }

    private static Message userMessage(String text) {
        return Message.builder()
                .role(ConversationRole.USER)
                .content(List.of(ContentBlock.builder().text(text).build()))
                .build();
    }
}
