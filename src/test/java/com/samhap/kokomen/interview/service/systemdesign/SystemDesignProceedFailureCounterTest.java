package com.samhap.kokomen.interview.service.systemdesign;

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
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.client.codec.StringCodec;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

class SystemDesignProceedFailureCounterTest extends BaseTest {

    // 면접 id, 질문 순번, 회원 id가 서로 다른 값이어야 둘을 바꿔 넣는 실수가 드러난다.
    private static final Long INTERVIEW_ID = 23L;
    private static final int QUESTION_ORDER = 6;
    private static final Long MEMBER_ID = 7L;
    private static final String REPEATED_FAILURE = "반복 실패";
    // Redis PTTL: 키가 없으면 -2, TTL이 없으면 -1
    private static final long NO_KEY = -2;
    private static final long NO_TTL = -1;

    @Autowired
    private SystemDesignProceedFailureCounter failureCounter;

    private Logger counterLogger;
    private ListAppender<ILoggingEvent> counterLogs;

    @BeforeEach
    void setUp() {
        counterLogger = (Logger) LoggerFactory.getLogger(SystemDesignProceedFailureCounter.class);
        counterLogs = new ListAppender<>();
        counterLogs.start();
        counterLogger.addAppender(counterLogs);
    }

    @AfterEach
    void tearDown() {
        counterLogger.detachAppender(counterLogs);
    }

    @Test
    void 키는_실패_횟수_접두사와_면접_id와_질문_순번이고_상태_키와_다르다() {
        // when
        String key = SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER);

        // then
        assertAll(
                () -> assertThat(key).isEqualTo("system-design:proceed:fail-count:23:6"),
                () -> assertThat(key)
                        .isNotEqualTo(SystemDesignProceedStateStore.createKey(INTERVIEW_ID, QUESTION_ORDER))
        );
    }

    // 첫 실패 뒤 TTL을 일부러 1분으로 줄여 둔다. 실패할 때마다 TTL을 다시 거는지(마지막 실패 기준) 처음 한 번만 거는지(첫 실패
    // 기준)가 이 값으로 갈린다.
    @Test
    void 실패를_기록할_때마다_횟수가_오르고_마지막_실패부터_1시간_뒤_만료된다() {
        // given
        String key = SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        redissonClient.getBucket(key, StringCodec.INSTANCE).expire(Duration.ofMinutes(1));

        // when
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);

        // then
        assertAll(
                () -> assertThat(SystemDesignProceedFailureCounter.TTL).isEqualTo(Duration.ofHours(1)),
                () -> assertThat(readCount(key)).isEqualTo("2"),
                () -> assertThat(remainTimeToLive(key)).isGreaterThan(Duration.ofMinutes(59).toMillis())
                        .isLessThanOrEqualTo(Duration.ofHours(1).toMillis())
        );
    }

    // 반복 실패 알림은 같은 질문이 결정적으로 거듭 실패하는 것(출력 잘림 반복)을 알아채려는 것이다. 요청이 몰려 시작 마감을 넘긴 실패와
    // 섞여도 가를 수 있게, 세 번째 연속 실패 로그에 원인별 횟수를 함께 남긴다.
    @Test
    void 세_번째_연속_실패_로그에_실패_원인이_함께_남는다() {
        // when
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.DEADLINE);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.DEADLINE);

        // then
        assertThat(errorMessages()).singleElement().satisfies(message -> assertThat(message)
                .contains(REPEATED_FAILURE, "failCount: 3", "LLM=1", "REJECTED=0", "DEADLINE=2"));
    }

    // 원인별 횟수 키도 연속 실패 횟수 키와 함께 마지막 실패부터 만료돼야 반복 실패 로그의 원인 합이 횟수와 맞는다. 0분에 LLM, 40분과
    // 80분에 DEADLINE으로 실패하면 세 번째 실패 로그는 LLM=1, DEADLINE=2다. Redis 시간은 앞당길 수 없어 키마다 남은 TTL을 40분씩 줄인다.
    @Test
    void 원인별_횟수는_연속_실패_횟수와_함께_마지막_실패부터_만료된다() {
        // when
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        elapse(Duration.ofMinutes(40));
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.DEADLINE);
        elapse(Duration.ofMinutes(40));
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.DEADLINE);

        // then
        assertAll(
                () -> assertThat(errorMessages()).singleElement().satisfies(message -> assertThat(message)
                        .contains(REPEATED_FAILURE, "failCount: 3", "LLM=1", "REJECTED=0", "DEADLINE=2")),
                () -> assertThat(counterKeys()).filteredOn(key -> remainTimeToLive(key) != NO_KEY)
                        .hasSize(3)
                        .allSatisfy(key -> assertThat(remainTimeToLive(key))
                                .isGreaterThan(Duration.ofMinutes(59).toMillis()))
        );
    }

    // 횟수는 올렸는데 TTL을 걸다 Redis가 실패한 경우다. 이미 아는 횟수로 반복 실패 알림은 그대로 남긴다.
    @Test
    void TTL을_걸다_Redis가_실패해도_세_번째_실패의_반복_실패_ERROR는_남긴다() {
        // given
        String key = SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getBucket(key);

        // when
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);

        // then
        assertAll(
                () -> assertThat(readCount(key)).isEqualTo("3"),
                () -> assertThat(errorMessages()).singleElement().satisfies(message -> assertThat(message)
                        .contains(REPEATED_FAILURE, "failCount: 3")),
                () -> assertThat(counterLogs.list).filteredOn(event -> event.getLevel() == Level.WARN).hasSize(1)
        );
    }

    // 사용자 동작은 바꾸지 않는다. 세 번째 실패부터 실패할 때마다 운영 알림(ERROR) 한 줄을 남긴다.
    @Test
    void 같은_질문에서_세_번째_실패부터_실패할_때마다_반복_실패_ERROR를_한_줄_남긴다() {
        // when
        for (int attempt = 1; attempt <= 4; attempt++) {
            failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        }

        // then
        assertThat(errorMessages()).satisfiesExactly(
                message -> assertThat(message).contains(REPEATED_FAILURE, "interviewId: 23", "questionOrder: 6",
                        "memberId: 7", "failCount: 3"),
                message -> assertThat(message).contains(REPEATED_FAILURE, "interviewId: 23", "questionOrder: 6",
                        "memberId: 7", "failCount: 4"));
    }

    @Test
    void 다른_질문과_다른_면접의_실패는_따로_센다() {
        // when
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER - 1, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID + 1, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);

        // then
        assertAll(
                () -> assertThat(readCount(SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER)))
                        .isEqualTo("2"),
                () -> assertThat(readCount(SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID,
                        QUESTION_ORDER - 1))).isEqualTo("1"),
                () -> assertThat(readCount(SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID + 1,
                        QUESTION_ORDER))).isEqualTo("1"),
                () -> assertThat(errorMessages()).isEmpty()
        );
    }

    @Test
    void 지우면_키가_없어지고_다음_실패는_1부터_센다() {
        // given
        String key = SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);

        // when
        failureCounter.clear(INTERVIEW_ID, QUESTION_ORDER);
        boolean existsAfterClear = redisTemplate.hasKey(key);
        failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID, ProceedFailureCause.LLM);

        // then
        assertAll(
                () -> assertThat(existsAfterClear).isFalse(),
                () -> assertThat(readCount(key)).isEqualTo("1")
        );
    }

    // 실패 횟수는 운영 신호일 뿐이다. Redis 오류가 채점 결과 기록(LLM_FAILED·COMPLETED)과 락 해제를 막지 않게 WARN만 남긴다.
    @Test
    void Redis가_실패해도_예외를_던지지_않고_WARN만_남긴다() {
        // given
        String key = SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER);
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getAtomicLong(key);
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getKeys();

        // when & then
        assertAll(
                () -> assertThatCode(() -> failureCounter.recordFailure(INTERVIEW_ID, QUESTION_ORDER, MEMBER_ID,
                        ProceedFailureCause.LLM))
                        .doesNotThrowAnyException(),
                () -> assertThatCode(() -> failureCounter.clear(INTERVIEW_ID, QUESTION_ORDER))
                        .doesNotThrowAnyException(),
                () -> assertThat(counterLogs.list).filteredOn(event -> event.getLevel() == Level.WARN).hasSize(2),
                () -> assertThat(errorMessages()).isEmpty()
        );
    }

    // 이 질문의 실패 횟수 키와 원인 키마다 남은 TTL을 elapsed만큼 줄인다. 남은 시간이 없으면 만료된 것이라 지운다.
    private void elapse(Duration elapsed) {
        for (String key : counterKeys()) {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            long remainingMillis = bucket.remainTimeToLive();
            if (remainingMillis == NO_KEY) {
                continue;
            }
            assertThat(remainingMillis).as("TTL 없이 남은 실패 횟수 키 %s", key).isNotEqualTo(NO_TTL);
            long leftMillis = remainingMillis - elapsed.toMillis();
            if (leftMillis <= 0) {
                bucket.delete();
            } else {
                bucket.expire(Duration.ofMillis(leftMillis));
            }
        }
    }

    private List<String> counterKeys() {
        List<String> keys = new ArrayList<>();
        keys.add(SystemDesignProceedFailureCounter.createKey(INTERVIEW_ID, QUESTION_ORDER));
        for (ProceedFailureCause cause : ProceedFailureCause.values()) {
            keys.add(SystemDesignProceedFailureCounter.createCauseKey(INTERVIEW_ID, QUESTION_ORDER, cause));
        }
        return keys;
    }

    private List<String> errorMessages() {
        return counterLogs.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private String readCount(String key) {
        return (String) redissonClient.getBucket(key, StringCodec.INSTANCE).get();
    }

    private long remainTimeToLive(String key) {
        return redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();
    }
}
