package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.fixture.async.CallerRunsTaskExecutor;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewEvaluationFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 워커를 손으로 조립해 실행기를 바꿔 끼운다. 기본은 제출한 작업을 호출 스레드에서 바로 실행하는 실행기라, submit이 돌아오면 평가·저장·
 * 상태 기록·락 해제가 모두 끝나 있다. LLM 클라이언트는 BaseTest의 목이다.
 */
class CodeReviewEvaluationAsyncServiceTest extends BaseTest {

    private static final CodeReviewSubmission SUBMISSION = new CodeReviewSubmission(
            CodeReviewInterviewTestSupport.REVIEW_COMMENTS, CodeReviewInterviewTestSupport.REVIEW_SUMMARY);
    private static final String REQUEST_ID_KEY = "requestId";

    @Autowired
    private CodeReviewReviewService reviewService;
    @Autowired
    private CodeReviewProceedStateStore stateStore;
    @Autowired
    private CodeReviewProceedFailureCounter failureCounter;
    @Autowired
    private SystemDesignProceedLock proceedLock;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private CodeReviewCommentRepository commentRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private RedisService redisService;

    private CodeReviewEvaluationAsyncService asyncService;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
        asyncService = assemble(new CallerRunsTaskExecutor());
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void 리뷰_평가에_성공하면_저장하고_COMPLETED를_쓰고_실패_횟수를_지우고_락을_푼다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        failureCounter.recordFailure(interviewId, CodeReviewProceedStateStore.REVIEW_STEP, member.getId());
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());

        // when
        asyncService.submitReview(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(stateStore.findState(interviewId, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isEqualTo(CodeReviewEvaluationState.EVALUATING),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("COMPLETED"),
                () -> assertThat(failCountExists(interviewId)).isFalse(),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    // 실패한 평가는 아무것도 저장·차감하지 않는다. 리뷰 제출본은 준비할 때 저장해 두었으니 남고, 프론트가 그것으로 다시 낸다.
    @Test
    void LLM이_실패하면_평가를_저장하지_않고_LLM_FAILED와_실패_횟수를_남기고_락을_푼다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any()))
                .willThrow(new ExternalApiException("코드 리뷰 평가 호출에 실패했습니다."));

        // when
        asyncService.submitReview(draft, lockValue);

        // then
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloaded.getReviewSummary()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(reloaded))
                        .hasSize(5).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("LLM_FAILED"),
                () -> assertThat(readFailCount(interviewId)).isEqualTo("1"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 평가_저장이_실패해도_LLM_FAILED이고_토큰은_그대로다() {
        // given
        Member member = saveMember(0);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());

        // when
        asyncService.submitReview(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("LLM_FAILED"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    // 큐가 가득 차 실행기가 거절하면 워커가 돌지 않는다. 제출 스레드가 실패를 기록하고 락을 푼다(예외는 던지지 않는다).
    @Test
    void 실행기가_거절하면_LLM_FAILED를_남기고_락을_푼다() {
        // given
        CodeReviewEvaluationAsyncService rejecting = assemble(new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new TaskRejectedException("큐가 가득 찼어요.");
            }
        });
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when
        rejecting.submitReview(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(readStateValue(interviewId)).isEqualTo("LLM_FAILED"),
                () -> assertThat(readFailCount(interviewId)).isEqualTo("1"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any())
        );
    }

    // 이 실행기에는 TaskDecorator가 없어 제출 스레드의 MDC를 직접 넘긴다. 워커 로그가 202를 응답한 요청과 이어진다.
    @Test
    void 제출_스레드의_MDC를_워커에_넘기고_끝나면_지운다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        AtomicReference<String> requestIdInWorker = new AtomicReference<>();
        given(codeReviewBedrockClient.evaluateReview(any())).willAnswer(invocation -> {
            requestIdInWorker.set(MDC.get(REQUEST_ID_KEY));
            return CodeReviewEvaluationFixture.review();
        });
        MDC.put(REQUEST_ID_KEY, "request-41");

        // when
        asyncService.submitReview(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(requestIdInWorker.get()).isEqualTo("request-41"),
                () -> assertThat(MDC.get(REQUEST_ID_KEY)).isNull()
        );
    }

    private CodeReviewEvaluationAsyncService assemble(ThreadPoolTaskExecutor executor) {
        return new CodeReviewEvaluationAsyncService(reviewService, codeReviewBedrockClient, stateStore,
                failureCounter, proceedLock, executor);
    }

    private CodeReviewInterview reloadInterview(Long interviewId) {
        return codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow();
    }

    private String readStateValue(Long interviewId) {
        return (String) redissonClient.getBucket(CodeReviewProceedStateStore.createKey(interviewId,
                CodeReviewProceedStateStore.REVIEW_STEP), StringCodec.INSTANCE).get();
    }

    private String readFailCount(Long interviewId) {
        return (String) redissonClient.getBucket(CodeReviewProceedFailureCounter.createKey(interviewId,
                CodeReviewProceedStateStore.REVIEW_STEP), StringCodec.INSTANCE).get();
    }

    private boolean failCountExists(Long interviewId) {
        return redissonClient.getBucket(CodeReviewProceedFailureCounter.createKey(interviewId,
                CodeReviewProceedStateStore.REVIEW_STEP), StringCodec.INSTANCE).isExists();
    }

    private boolean lockHeld(Member member) {
        return redisService.get(InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId()),
                String.class).isPresent();
    }

    private Member saveMember(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private int readTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount()
                + tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow().getTokenCount();
    }
}
