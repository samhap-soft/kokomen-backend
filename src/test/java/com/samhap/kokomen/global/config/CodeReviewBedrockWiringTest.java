package com.samhap.kokomen.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.samhap.kokomen.global.external.bedrock.BedrockConverseClient;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseProperties;
import com.samhap.kokomen.global.fixture.bedrock.BedrockConversePropertiesFixture;
import com.samhap.kokomen.interview.external.CodeReviewBedrockClient;
import com.samhap.kokomen.interview.external.CodeReviewLlmMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 코드 리뷰 평가 클라이언트가 공용 converse 빈(소켓 60초, SDK 기본 재시도 최대 4회)이 아니라 시스템 설계 채점과 같은 전용 빈(소켓 70초,
 * 전체 호출 85초, 2회 시도)에 물리는지 고정한다. 전용 빈의 타임아웃·재시도 값은 SystemDesignBedrockWiringTest가 고정한다.
 */
class CodeReviewBedrockWiringTest {

    private static final BedrockConverseProperties PROPERTIES = BedrockConversePropertiesFixture.create();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withPropertyValues(BedrockConversePropertiesFixture.propertyValues(PROPERTIES))
            .withUserConfiguration(AwsConfig.class, SystemDesignBedrockWiringTest.TestBeans.class)
            .withBean(SimpleMeterRegistry.class)
            .withBean(CodeReviewLlmMetrics.class)
            .withBean(CodeReviewBedrockClient.class);

    @Test
    void 코드_리뷰_클라이언트는_채점_전용_converse_클라이언트를_주입받는다() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            Object injected = ReflectionTestUtils.getField(context.getBean(CodeReviewBedrockClient.class),
                    "converseClient");
            assertThat(injected).isSameAs(context.getBean("systemDesignAnswerBedrockConverseClient"))
                    .isNotSameAs(context.getBean(BedrockConverseClient.class));
        });
    }
}
