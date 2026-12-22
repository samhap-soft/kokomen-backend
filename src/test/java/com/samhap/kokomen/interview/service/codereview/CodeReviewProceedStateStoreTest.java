package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willThrow;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.RedisException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedStateStore;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CodeReviewProceedStateStoreTest extends BaseTest {

    // 면접 id와 단계가 서로 다른 값이어야 둘을 바꿔 넣는 실수가 드러난다.
    private static final Long INTERVIEW_ID = 17L;
    private static final int QUESTION_ORDER = 3;
    private static final String ATTEMPT_ID = "attempt-1";
    private static final String OTHER_ATTEMPT_ID = "attempt-2";

    @Autowired
    private CodeReviewProceedStateStore stateStore;
    @Autowired
    private RedisService redisService;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void 키는_코드_리뷰_접두사와_면접_id와_단계다_리뷰는_0단계다() {
        // when
        String reviewKey = CodeReviewProceedStateStore.createKey(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP);
        String questionKey = CodeReviewProceedStateStore.createKey(INTERVIEW_ID, QUESTION_ORDER);

        // then
        assertAll(
                () -> assertThat(reviewKey).isEqualTo("code-review:proceed:state:17:0"),
                () -> assertThat(questionKey).isEqualTo("code-review:proceed:state:17:3"),
                // 기존 면접(질문 PK 기준)·시스템 설계 키와 접두사가 달라 다른 폴링이 이 키를 읽지 않는다.
                () -> assertThat(questionKey)
                        .doesNotStartWith(InterviewProceedFacadeService.INTERVIEW_PROCEED_STATE_KEY_PREFIX)
                        .doesNotStartWith(SystemDesignProceedStateStore.KEY_PREFIX)
        );
    }

    // 워커는 이 값이 자기 시도의 LLM_PENDING인지로 자기가 지금 시도인지 안다.
    @Test
    void 값은_상태와_시도_id다() {
        // when
        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        String pending = readValue(INTERVIEW_ID, QUESTION_ORDER);
        stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        String failed = readValue(INTERVIEW_ID, QUESTION_ORDER);

        // then
        assertAll(
                () -> assertThat(pending).isEqualTo("LLM_PENDING:attempt-1"),
                () -> assertThat(failed).isEqualTo("LLM_FAILED:attempt-1")
        );
    }

    // 결과가 저장되지 않은 단계만 이 값을 본다. 워커는 저장을 커밋한 뒤 COMPLETED를 쓰므로 저장 전에 보인 COMPLETED는 평가 중이다.
    @Test
    void 기록한_상태를_평가_상태로_읽는다() {
        // when & then
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.NONE);

        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.EVALUATING);

        stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.FAILED);

        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, OTHER_ATTEMPT_ID);
        stateStore.markCompleted(INTERVIEW_ID, QUESTION_ORDER, OTHER_ATTEMPT_ID);
        assertAll(
                () -> assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER))
                        .isEqualTo(CodeReviewEvaluationState.EVALUATING),
                // 같은 면접의 다른 단계와 다른 면접의 같은 단계에는 기록하지 않는다.
                () -> assertThat(stateStore.findState(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isEqualTo(CodeReviewEvaluationState.NONE),
                () -> assertThat(stateStore.findState(INTERVIEW_ID + 1, QUESTION_ORDER))
                        .isEqualTo(CodeReviewEvaluationState.NONE)
        );
    }

    // 진행 락과 평가 상태가 TTL로 풀린 뒤 다시 낸 제출이 새 시도를 게시했으면, 앞 시도의 워커는 그 상태를 바꾸지 못한다.
    @Test
    void COMPLETED와_LLM_FAILED는_그_시도의_LLM_PENDING일_때만_쓴다() {
        // given
        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, OTHER_ATTEMPT_ID);

        // when
        boolean failed = stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        boolean completed = stateStore.markCompleted(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);

        // then
        assertAll(
                () -> assertThat(failed).isFalse(),
                () -> assertThat(completed).isFalse(),
                () -> assertThat(readValue(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo("LLM_PENDING:attempt-2")
        );
    }

    // 상태가 TTL로 사라졌으면 폴링은 이미 기록이 없는 것으로 본다. 늦게 끝난 시도가 그 위에 새로 쓰지 않는다.
    @Test
    void 상태가_없으면_COMPLETED와_LLM_FAILED를_쓰지_않는다() {
        // when
        boolean failed = stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        boolean completed = stateStore.markCompleted(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);

        // then
        assertAll(
                () -> assertThat(failed).isFalse(),
                () -> assertThat(completed).isFalse(),
                () -> assertThat(readValue(INTERVIEW_ID, QUESTION_ORDER)).isNull()
        );
    }

    // 실패를 기록한 시도는 더 이상 평가 중이 아니다. 같은 기록을 다시 보내면(응답을 잃은 명령을 다시 보낸 경우) 바꾼 것으로 본다.
    @Test
    void 기록을_마친_시도의_상태는_다른_상태로_바꾸지_않는다() {
        // given
        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);

        // when
        boolean failedAgain = stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        boolean completed = stateStore.markCompleted(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);

        // then
        assertAll(
                () -> assertThat(failedAgain).isTrue(),
                () -> assertThat(completed).isFalse(),
                () -> assertThat(readValue(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo("LLM_FAILED:attempt-1")
        );
    }

    @Test
    void 지금_시도는_그_단계의_값이_그_시도의_LLM_PENDING인_시도다() {
        // given
        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);

        // when & then
        assertAll(
                () -> assertThatCode(() -> stateStore.verifyCurrentAttempt(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID))
                        .doesNotThrowAnyException(),
                () -> assertThatThrownBy(
                        () -> stateStore.verifyCurrentAttempt(INTERVIEW_ID, QUESTION_ORDER, OTHER_ATTEMPT_ID))
                        .isInstanceOf(CodeReviewStaleEvaluationException.class),
                () -> assertThatThrownBy(() -> stateStore.verifyCurrentAttempt(INTERVIEW_ID,
                        CodeReviewProceedStateStore.REVIEW_STEP, ATTEMPT_ID))
                        .isInstanceOf(CodeReviewStaleEvaluationException.class)
        );
        stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID);
        assertThatThrownBy(() -> stateStore.verifyCurrentAttempt(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
    }

    // 제출 준비는 새 시도의 LLM_PENDING을 커밋 전에 쓴다. 준비가 커밋되지 않으면(롤백, 커밋 실패) 그 시도의 값만 지우고, 앞 시도의
    // LLM_FAILED는 되살리지 않는다. 그사이 다른 시도가 덮어쓴 값은 남긴다.
    @Test
    void 트랜잭션_안에서_쓴_LLM_PENDING은_커밋되면_남고_커밋되지_않으면_그_시도의_값만_지운다() {
        // given
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        stateStore.markPending(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP, "earlier-attempt");
        stateStore.markFailed(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP, "earlier-attempt");

        // when
        transaction.executeWithoutResult(status ->
                stateStore.markPendingInTransaction(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID));
        transaction.executeWithoutResult(status -> {
            stateStore.markPendingInTransaction(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP, ATTEMPT_ID);
            status.setRollbackOnly();
        });
        transaction.executeWithoutResult(status -> {
            stateStore.markPendingInTransaction(INTERVIEW_ID + 1, QUESTION_ORDER, ATTEMPT_ID);
            stateStore.markPending(INTERVIEW_ID + 1, QUESTION_ORDER, OTHER_ATTEMPT_ID);
            status.setRollbackOnly();
        });

        // then
        assertAll(
                () -> assertThat(readValue(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo("LLM_PENDING:attempt-1"),
                () -> assertThat(readValue(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP)).isNull(),
                () -> assertThat(readValue(INTERVIEW_ID + 1, QUESTION_ORDER)).isEqualTo("LLM_PENDING:attempt-2")
        );
    }

    // 되돌리기를 걸 트랜잭션이 없으면 쓰지 않는다. 트랜잭션 밖에서 쓰면 제출이 실패해도 LLM_PENDING이 TTL(5분) 동안 남는다.
    @Test
    void 트랜잭션_밖에서는_새_시도의_LLM_PENDING을_쓰지_않는다() {
        // when & then
        assertThatThrownBy(() -> stateStore.markPendingInTransaction(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID))
                .isInstanceOf(IllegalStateException.class);
        assertThat(readValue(INTERVIEW_ID, QUESTION_ORDER)).isNull();
    }

    @Test
    void 상태는_5분_뒤_만료된다() {
        // given
        String key = CodeReviewProceedStateStore.createKey(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP);

        // when
        stateStore.markPending(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP, ATTEMPT_ID);
        long pendingTimeToLive = redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();
        stateStore.markFailed(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP, ATTEMPT_ID);
        long failedTimeToLive = redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();

        // then
        assertAll(
                () -> assertThat(CodeReviewProceedStateStore.TTL).isEqualTo(Duration.ofMinutes(5)),
                () -> assertThat(pendingTimeToLive).isGreaterThan(Duration.ofMinutes(4).toMillis())
                        .isLessThanOrEqualTo(Duration.ofMinutes(5).toMillis()),
                () -> assertThat(failedTimeToLive).isGreaterThan(Duration.ofMinutes(4).toMillis())
                        .isLessThanOrEqualTo(Duration.ofMinutes(5).toMillis())
        );
    }

    @Test
    void 조회할_때_Redis가_실패하면_사용자_문구의_503이고_원인은_레디스_예외다() {
        // given
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(INTERVIEW_ID, QUESTION_ORDER), StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> stateStore.findState(INTERVIEW_ID, QUESTION_ORDER))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("일시적인 문제로 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요.")
                .hasCauseInstanceOf(RedisException.class);
    }

    // 새 시도의 LLM_PENDING은 제출을 받는 요청 스레드가 쓴다. 조회와 같이 사용자 문구의 503으로 답한다.
    @Test
    void LLM_PENDING을_쓸_때_Redis가_실패하면_사용자_문구의_503이고_원인은_레디스_예외다() {
        // given
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(INTERVIEW_ID, QUESTION_ORDER), StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER, ATTEMPT_ID))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("일시적인 문제로 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요.")
                .hasCauseInstanceOf(RedisException.class);
    }

    private String readValue(Long interviewId, int step) {
        return redisService.get(CodeReviewProceedStateStore.createKey(interviewId, step), String.class).orElse(null);
    }
}
