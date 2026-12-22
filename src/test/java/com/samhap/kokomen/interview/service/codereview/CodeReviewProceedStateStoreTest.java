package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willThrow;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.RedisException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedStateStore;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;

class CodeReviewProceedStateStoreTest extends BaseTest {

    // 면접 id와 단계가 서로 다른 값이어야 둘을 바꿔 넣는 실수가 드러난다.
    private static final Long INTERVIEW_ID = 17L;
    private static final int QUESTION_ORDER = 3;

    @Autowired
    private CodeReviewProceedStateStore stateStore;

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

    // 결과가 저장되지 않은 단계만 이 값을 본다. 워커는 저장을 커밋한 뒤 COMPLETED를 쓰므로 저장 전에 보인 COMPLETED는 평가 중이다.
    @Test
    void 기록한_상태를_평가_상태로_읽는다() {
        // when & then
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.NONE);

        stateStore.markPending(INTERVIEW_ID, QUESTION_ORDER);
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.EVALUATING);

        stateStore.markFailed(INTERVIEW_ID, QUESTION_ORDER);
        assertThat(stateStore.findState(INTERVIEW_ID, QUESTION_ORDER)).isEqualTo(CodeReviewEvaluationState.FAILED);

        stateStore.markCompleted(INTERVIEW_ID, QUESTION_ORDER);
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

    @Test
    void 상태는_5분_뒤_만료된다() {
        // given
        String key = CodeReviewProceedStateStore.createKey(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP);

        // when
        stateStore.markPending(INTERVIEW_ID, CodeReviewProceedStateStore.REVIEW_STEP);
        long pendingTimeToLive = redissonClient.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();

        // then
        assertAll(
                () -> assertThat(CodeReviewProceedStateStore.TTL).isEqualTo(Duration.ofMinutes(5)),
                () -> assertThat(pendingTimeToLive).isGreaterThan(Duration.ofMinutes(4).toMillis())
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
}
