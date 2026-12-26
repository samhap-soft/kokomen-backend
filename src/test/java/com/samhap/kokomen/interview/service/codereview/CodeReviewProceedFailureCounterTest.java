package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willThrow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.interview.domain.ProceedFailureCause;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

class CodeReviewProceedFailureCounterTest extends BaseTest {

    private static final Long INTERVIEW_ID = 23L;
    private static final int STEP = 0;
    private static final Long MEMBER_ID = 7L;

    @Autowired
    private CodeReviewProceedFailureCounter failureCounter;

    private Logger counterLogger;
    private ListAppender<ILoggingEvent> counterLogs;

    @BeforeEach
    void setUp() {
        counterLogger = (Logger) LoggerFactory.getLogger(CodeReviewProceedFailureCounter.class);
        counterLogs = new ListAppender<>();
        counterLogs.start();
        counterLogger.addAppender(counterLogs);
    }

    @AfterEach
    void tearDown() {
        counterLogger.detachAppender(counterLogs);
    }

    @Test
    void 키는_실패_횟수_접두사와_면접_id와_단계이고_상태_키와_다르다() {
        String key = CodeReviewProceedFailureCounter.createKey(INTERVIEW_ID, STEP);

        assertAll(
                () -> assertThat(key).isEqualTo("code-review:proceed:fail-count:23:0"),
                () -> assertThat(key).isNotEqualTo(CodeReviewProceedStateStore.createKey(INTERVIEW_ID, STEP))
        );
    }

    // 반복 실패 알림은 같은 단계가 결정적으로 거듭 실패하는 것(출력 잘림 반복)을 알아채려는 것이다. 요청이 몰려 시작 마감을 넘긴 실패와
    // 섞여도 가를 수 있게, 세 번째 연속 실패 로그에 원인별 횟수를 함께 남긴다.
    @Test
    void 세_번째_연속_실패_로그에_실패_원인이_함께_남는다() {
        // when
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.DEADLINE);
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.DEADLINE);

        // then
        assertThat(counterLogs.list).filteredOn(event -> event.getLevel() == Level.ERROR)
                .singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                        .contains("failCount: 3", "LLM=1", "REJECTED=0", "DEADLINE=2"));
    }

    // 실패할 때마다 TTL을 다시 거는지(마지막 실패 기준) 보려고 첫 실패 뒤 TTL을 1분으로 줄여 둔다.
    @Test
    void 실패마다_횟수가_오르고_마지막_실패부터_1시간_뒤_만료되며_세_번째부터_반복_실패_ERROR를_남긴다() {
        // given
        String key = CodeReviewProceedFailureCounter.createKey(INTERVIEW_ID, STEP);
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.LLM);
        redissonClient.getBucket(key, StringCodec.INSTANCE).expire(Duration.ofMinutes(1));

        // when
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.LLM);
        long errorsAfterTwo = errorCount();
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.LLM);

        // then
        assertAll(
                () -> assertThat(redissonClient.getBucket(key, StringCodec.INSTANCE).get()).isEqualTo("3"),
                () -> assertThat(redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive())
                        .isGreaterThan(Duration.ofMinutes(59).toMillis()),
                () -> assertThat(errorsAfterTwo).isZero(),
                () -> assertThat(counterLogs.list).filteredOn(event -> event.getLevel() == Level.ERROR)
                        .singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                                .contains("코드 리뷰 평가 반복 실패", "interviewId: 23", "step: 0", "failCount: 3"))
        );
    }

    @Test
    void 성공하면_횟수를_지운다() {
        // given
        failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID, ProceedFailureCause.LLM);

        // when
        failureCounter.clear(INTERVIEW_ID, STEP);

        // then
        assertThat(redissonClient.getBucket(CodeReviewProceedFailureCounter.createKey(INTERVIEW_ID, STEP),
                StringCodec.INSTANCE).isExists()).isFalse();
    }

    // 운영 신호일 뿐이라 Redis 오류가 평가 상태 기록과 락 해제를 막지 않는다.
    @Test
    void Redis_오류는_WARN만_남기고_삼킨다() {
        // given
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getAtomicLong(CodeReviewProceedFailureCounter.createKey(INTERVIEW_ID, STEP));
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getKeys();

        // when & then
        assertAll(
                () -> assertThatCode(() -> failureCounter.recordFailure(INTERVIEW_ID, STEP, MEMBER_ID,
                        ProceedFailureCause.LLM))
                        .doesNotThrowAnyException(),
                () -> assertThatCode(() -> failureCounter.clear(INTERVIEW_ID, STEP)).doesNotThrowAnyException(),
                () -> assertThat(counterLogs.list).isNotEmpty()
                        .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN))
        );
    }

    private long errorCount() {
        return counterLogs.list.stream().filter(event -> event.getLevel() == Level.ERROR).count();
    }
}
