package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.exception.RedisException;
import com.samhap.kokomen.global.config.AsyncConfig;
import com.samhap.kokomen.global.fixture.async.CallerRunsTaskExecutor;
import com.samhap.kokomen.global.fixture.async.ManualTaskExecutor;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewEvaluationFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.ProceedFailureCause;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewAnswerService.AnswerDraft;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.slf4j.LoggerFactory;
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
    private CodeReviewAnswerService answerService;
    @Autowired
    private CodeReviewQuestionRepository questionRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private CodeReviewProceedStateStore stateStore;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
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
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;

    private static final String FLOW = "code-review";
    private static final String FLOW_TAG = "flow";
    private static final String DEADLINE_EXPIRED_METRIC = "bedrock_flow_deadline_expired";
    private static final String REJECTED_METRIC = "bedrock_flow_rejected";
    private static final Duration DEADLINE = AsyncConfig.BEDROCK_FLOW_START_DEADLINE;

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private CodeReviewEvaluationAsyncService asyncService;
    private Logger workerLogger;
    private ListAppender<ILoggingEvent> workerLogs;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
        asyncService = assemble(new CallerRunsTaskExecutor());
        workerLogger = (Logger) LoggerFactory.getLogger(CodeReviewEvaluationAsyncService.class);
        workerLogs = new ListAppender<>();
        workerLogs.start();
        workerLogger.addAppender(workerLogs);
    }

    @AfterEach
    void tearDown() {
        workerLogger.detachAppender(workerLogs);
        MDC.clear();
    }

    @Test
    void 리뷰_평가에_성공하면_저장하고_COMPLETED를_쓰고_실패_횟수를_지우고_락을_푼다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        failureCounter.recordFailure(interviewId, CodeReviewProceedStateStore.REVIEW_STEP, member.getId(),
                ProceedFailureCause.LLM);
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

    // 저장 트랜잭션(평가·첫 질문·차감)이 커밋된 뒤 토큰 락 해제만 실패한 경우다. 결과와 차감은 이미 함께 커밋됐으므로 실패가 아니다.
    // 실패로 적으면 그 단계의 연속 실패 횟수가 거짓으로 오른다.
    @Test
    void 차감_뒤_락_해제가_실패해도_실패_횟수가_오르지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());
        raceTestSupport.failLockReleaseOnce(CodeReviewRaceTestSupport.tokenLockKey(member.getId()));

        // when
        asyncService.submitReview(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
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

    // 평가하는 동안(락과 평가 상태가 TTL로 풀린 뒤) 리뷰를 다시 냈으면 앞 평가는 버린다. 평가 상태와 실패 횟수는 새 제출본의 것이라,
    // LLM_FAILED로 덮으면 새 제출본을 평가하는 중에도 화면이 실패로 바뀐다.
    @Test
    void 다시_낸_리뷰의_앞_평가는_버리고_평가_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft staleDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        stateTestSupport.expire(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        reviewService.prepare(interviewId, member.getId(), new CodeReviewSubmission(
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "다시 낸 총평"));
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());

        // when
        asyncService.submitReview(staleDraft, lockValue);

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("LLM_PENDING"),
                () -> assertThat(failCountExists(interviewId)).isFalse(),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 앞 시도의 LLM 호출이 늦게 실패해도, 그사이 다시 낸 리뷰(지금 시도)의 평가 상태를 LLM_FAILED로 덮거나 그 실패 횟수를 늘리지 않는다.
    // 폴링이 평가 중인 새 제출본을 실패로 보이게 된다(교차 리뷰 #4). 로그만 남긴다.
    @Test
    void 앞_시도의_리뷰_평가가_실패해도_지금_시도의_평가_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft staleDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        stateTestSupport.expire(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        ReviewDraft currentDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any()))
                .willThrow(new ExternalApiException("코드 리뷰 평가 호출에 실패했습니다."));

        // when
        asyncService.submitReview(staleDraft, lockValue);

        // then
        assertAll(
                () -> assertThat(stateTestSupport.readRawValue(interviewId, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isEqualTo("LLM_PENDING:" + currentDraft.attemptId()),
                () -> assertThat(failCountExists(interviewId)).isFalse(),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(workerLogs.list).anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("지금 시도가 아니", "interviewId: " + interviewId);
                })
        );
    }

    @Test
    void 앞_시도의_답변_채점이_실패해도_지금_시도의_채점_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        AnswerDraft staleDraft = answerService.prepare(interviewId, member.getId(), 2, "회원 id를 비교해요.");
        stateTestSupport.expire(interviewId, 2);
        AnswerDraft currentDraft = answerService.prepare(interviewId, member.getId(), 2, "고친 답변이에요.");
        given(codeReviewBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("코드 리뷰 답변 채점 호출에 실패했습니다."));

        // when
        asyncService.submitAnswer(staleDraft, lockValue);

        // then
        assertAll(
                () -> assertThat(stateTestSupport.readRawValue(interviewId, 2))
                        .isEqualTo("LLM_PENDING:" + currentDraft.attemptId()),
                () -> assertThat(readFailCount(interviewId, 2)).isNull(),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(workerLogs.list).anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("지금 시도가 아니", "interviewId: " + interviewId);
                })
        );
    }

    // 요청이 몰려 제출 뒤 시작 마감 안에 시작하지 못한 리뷰 평가는 LLM을 부르지 않는다. 이 시도의 LLM_FAILED와 실패 횟수(원인 DEADLINE)를
    // 남기고 락을 푼다. 저장·차감은 없다.
    @Test
    void 마감을_넘겨_시작한_리뷰_평가는_LLM을_부르지_않고_이_시도의_LLM_FAILED와_실패_횟수를_남긴다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submitReview(draft, lockValue);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any()),
                () -> assertThat(stateTestSupport.readRawValue(interviewId, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isEqualTo("LLM_FAILED:" + draft.attemptId()),
                () -> assertThat(readFailCount(interviewId)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewId, CodeReviewProceedStateStore.REVIEW_STEP,
                        ProceedFailureCause.DEADLINE)).isEqualTo("1"),
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isOne(),
                () -> assertThat(meterRegistry.get(DEADLINE_EXPIRED_METRIC).tag(FLOW_TAG, FLOW).counter().count())
                        .isOne()
        );
    }

    // 큐에서 기다리는 동안 진행 락과 평가 상태가 TTL로 풀려 같은 리뷰를 다시 냈으면, 마감을 넘긴 앞 시도는 지금 시도의 평가 상태를 실패로
    // 덮거나 그 실패 횟수를 늘리지 않는다(시도 id로 거른다).
    @Test
    void 마감을_넘긴_앞_시도는_지금_시도의_평가_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft staleDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submitReview(staleDraft, lockValue);
        stateTestSupport.expire(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        ReviewDraft currentDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any()),
                () -> assertThat(stateTestSupport.readRawValue(interviewId, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isEqualTo("LLM_PENDING:" + currentDraft.attemptId()),
                () -> assertThat(failCountExists(interviewId)).isFalse()
        );
    }

    // 3번째 답변(마지막 꼬리질문)도 같은 시작 마감(5초)이다. 마감을 넘기면 마지막 답변 채점을 부르지 않아 면접을 끝내지 않는다.
    @Test
    void 마감을_넘겨_시작한_마지막_꼬리질문_채점은_LLM을_부르지_않고_면접을_끝내지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, "예외를 그대로 던지겠어요.");
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submitAnswer(draft, lockValue);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(codeReviewBedrockClient, never()).evaluateEnd(any()),
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isTrue(),
                () -> assertThat(readStateValue(interviewId, 3)).isEqualTo("LLM_FAILED"),
                () -> assertThat(readTokenCount(member)).isOne(),
                () -> assertThat(lockHeld(member)).isFalse()
        );
    }

    // 경계: 기다린 시간이 정확히 시작 마감이면 마감 안이다(넘었을 때만 끊는다).
    @Test
    void 마감까지만_기다린_리뷰_평가는_그대로_LLM을_부른다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submitReview(draft, lockValue);

        // when
        clock.add(DEADLINE);
        executor.runAll();

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("COMPLETED"),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    @Test
    void 마감을_넘기면_흐름과_기다린_시간을_ERROR로_한_줄_남긴다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submitReview(draft, lockValue);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertThat(workerLogs.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList())
                .singleElement()
                .satisfies(message -> assertThat(message).contains("flow: " + FLOW, "interviewId: " + interviewId,
                        "step: " + CodeReviewProceedStateStore.REVIEW_STEP,
                        "waitedMillis: " + DEADLINE.plusMillis(1).toMillis()));
    }

    // 큐가 가득 차 실행기가 거절하면 워커가 돌지 않는다. 제출 스레드가 실패를 기록하고 락을 푼다(예외는 던지지 않는다).
    @Test
    void 실행기가_거절하면_LLM_FAILED를_남기고_락을_푼다() {
        // given
        CodeReviewEvaluationAsyncService rejecting = assemble(rejectingExecutor());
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
                () -> assertThat(readFailCauseCount(interviewId, CodeReviewProceedStateStore.REVIEW_STEP,
                        ProceedFailureCause.REJECTED)).isEqualTo("1"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any()),
                () -> assertThat(meterRegistry.get(REJECTED_METRIC).tag(FLOW_TAG, FLOW).counter().count()).isOne()
        );
    }

    // 실패를 기록하다 Redis가 실패하면 지금 시도인지 알 수 없어 실패 횟수를 세지 않는다. 예외를 던지지 않고 락을 푼다. 평가 상태는
    // LLM_PENDING으로 남고 폴링은 TTL이 지나면 실패로 본다.
    @Test
    void 실패_기록이_Redis_오류로_실패하면_실패_횟수를_세지_않고_예외_없이_락을_푼다() {
        // given
        CodeReviewProceedStateStore failingStore = spy(stateStore);
        willThrow(new RedisException("레디스 예외 발생")).given(failingStore).markFailed(anyLong(), anyInt(), anyString());
        CodeReviewEvaluationAsyncService rejecting = assemble(rejectingExecutor(), failingStore);
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when & then
        assertThatCode(() -> rejecting.submitReview(draft, lockValue)).doesNotThrowAnyException();
        assertAll(
                () -> assertThat(failCountExists(interviewId)).isFalse(),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readStateValue(interviewId)).isEqualTo("LLM_PENDING"),
                () -> assertThat(workerLogs.list).anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("실패 상태 기록 실패", "interviewId: " + interviewId);
                })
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

    @Test
    void 첫_두_답변은_답변_채점으로_다음_질문을_저장하고_그_질문_순번에_COMPLETED를_쓴다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 1, "재고가 음수가 돼요.");
        given(codeReviewBedrockClient.evaluateAnswer(any())).willReturn(
                new CodeReviewAnswerEvaluation(AnswerRank.B, "피드백", "쿠폰은 어떻게 확인하나요?"));

        // when
        asyncService.submitAnswer(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(
                        reloadInterview(interviewId))).hasSize(2),
                () -> assertThat(readStateValue(interviewId, 1)).isEqualTo("COMPLETED"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> verify(codeReviewBedrockClient, never()).evaluateEnd(any())
        );
    }

    @Test
    void 마지막_답변은_마지막_답변_채점으로_면접을_끝낸다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, "예외를 그대로 던지겠어요.");
        given(codeReviewBedrockClient.evaluateEnd(any())).willReturn(
                new CodeReviewEndEvaluation(AnswerRank.A, "피드백", "종합 피드백이에요."));

        // when
        asyncService.submitAnswer(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isFalse(),
                () -> assertThat(readStateValue(interviewId, 3)).isEqualTo("COMPLETED"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> verify(codeReviewBedrockClient, never()).evaluateAnswer(any())
        );
    }

    @Test
    void 답변_채점이_실패하면_답변을_저장하지_않고_그_질문_순번에_LLM_FAILED와_실패_횟수를_남긴다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        String lockValue = proceedLock.acquire(member.getId());
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, "회원 id를 비교해요.");
        given(codeReviewBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("코드 리뷰 답변 채점 호출에 실패했습니다."));

        // when
        asyncService.submitAnswer(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(
                        reloadInterview(interviewId))).hasSize(2),
                () -> assertThat(readStateValue(interviewId, 2)).isEqualTo("LLM_FAILED"),
                () -> assertThat(readFailCount(interviewId, 2)).isEqualTo("1"),
                () -> assertThat(lockHeld(member)).isFalse(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 리뷰 평가와 꼬리질문 답변 세 개가 저장될 때마다 1개씩, 면접 전체에 토큰 4개를 쓴다(시작할 때 확인하는 4개와 같다).
    // 리포트 점수 = round(100 × (0.5 × 2/3 + 0.5 × (B 0.75 × 3 + A 1.0) / 4)) = round(33.33 + 40.63) = 74
    // 등급 점수 합 = B 10 × 3 + A 20 = 50
    @Test
    void 리뷰부터_마지막_답변까지_저장마다_토큰을_1개씩_모두_4개_쓰고_면접이_끝난다() {
        // given
        Member member = saveMember(4);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());
        given(codeReviewBedrockClient.evaluateAnswer(any())).willReturn(
                new CodeReviewAnswerEvaluation(AnswerRank.B, "피드백", "다음 꼬리질문이에요."));
        given(codeReviewBedrockClient.evaluateEnd(any())).willReturn(
                new CodeReviewEndEvaluation(AnswerRank.A, "피드백", "종합 피드백이에요."));

        // when
        asyncService.submitReview(reviewService.prepare(interviewId, member.getId(), SUBMISSION),
                proceedLock.acquire(member.getId()));
        for (int questionOrder = 1; questionOrder <= CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT; questionOrder++) {
            asyncService.submitAnswer(answerService.prepare(interviewId, member.getId(), questionOrder,
                    "답변 " + questionOrder), proceedLock.acquire(member.getId()));
        }

        // then
        Interview interview = interviewRepository.findById(interviewId).orElseThrow();
        assertAll(
                () -> assertThat(interview.isInProgress()).isFalse(),
                () -> assertThat(interview.getTotalFeedback()).isEqualTo("종합 피드백이에요."),
                () -> assertThat(interview.getTotalScore()).isEqualTo(50),
                () -> assertThat(reloadInterview(interviewId).getReportScore()).isEqualTo(74),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(
                        reloadInterview(interviewId))).hasSize(CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT),
                () -> assertThat(readTokenCount(member)).isZero(),
                () -> assertThat(lockHeld(member)).isFalse()
        );
    }

    private CodeReviewEvaluationAsyncService assemble(ThreadPoolTaskExecutor executor) {
        return assemble(executor, stateStore);
    }

    private CodeReviewEvaluationAsyncService assemble(ThreadPoolTaskExecutor executor,
                                                      CodeReviewProceedStateStore store) {
        return new CodeReviewEvaluationAsyncService(reviewService, answerService, codeReviewBedrockClient, store,
                failureCounter, proceedLock, executor, meterRegistry);
    }

    // 큐가 가득 찬 실행기
    private static ThreadPoolTaskExecutor rejectingExecutor() {
        return new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new TaskRejectedException("큐가 가득 찼어요.");
            }
        };
    }

    private CodeReviewInterview reloadInterview(Long interviewId) {
        return codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow();
    }

    private String readStateValue(Long interviewId) {
        return readStateValue(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
    }

    private String readStateValue(Long interviewId, int step) {
        return stateTestSupport.readState(interviewId, step);
    }

    private String readFailCount(Long interviewId) {
        return readFailCount(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
    }

    private String readFailCount(Long interviewId, int step) {
        return (String) redissonClient.getBucket(CodeReviewProceedFailureCounter.createKey(interviewId, step),
                StringCodec.INSTANCE).get();
    }

    private String readFailCauseCount(Long interviewId, int step, ProceedFailureCause cause) {
        return (String) redissonClient.getBucket(CodeReviewProceedFailureCounter.createCauseKey(interviewId, step,
                cause), StringCodec.INSTANCE).get();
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
