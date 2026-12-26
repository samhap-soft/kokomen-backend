package com.samhap.kokomen.interview.service.systemdesign;

import static com.samhap.kokomen.answer.domain.AnswerRank.A;
import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.C;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.config.AsyncConfig;
import com.samhap.kokomen.global.fixture.async.CallerRunsTaskExecutor;
import com.samhap.kokomen.global.fixture.async.ManualTaskExecutor;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignDiagramFixture;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignInterviewTestSupport;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignProblemContextFixture;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.ProceedFailureCause;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignAnswer;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignDiagram;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignInterview;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignQuestion;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignStage;
import com.samhap.kokomen.interview.external.dto.response.SystemDesignAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.SystemDesignEndEvaluation;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignAnswerRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignInterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignQuestionRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignAnswerCompletedResponse;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignAnswerService.SystemDesignAnswerDraft;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.interview.tool.SystemDesignProblemContext.EvaluationPoint;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import com.samhap.kokomen.token.service.TokenFacadeService;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScript;
import org.redisson.client.codec.StringCodec;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 워커를 손으로 조립해 실행기를 바꿔 끼운다. 기본은 제출한 작업을 호출 스레드에서 바로 실행하는 실행기라, submit이 돌아오면
 * 채점·저장·상태 기록·락 해제가 모두 끝나 있다. LLM 클라이언트는 BaseTest의 목이다.
 */
class SystemDesignAnswerAsyncServiceTest extends BaseTest {

    private static final String ANSWER_CONTENT = "API 서버 앞에 Redis 캐시를 두고, 캐시에 없을 때만 DB를 읽어요.";
    private static final SystemDesignDiagram SUBMITTED_DIAGRAM = SystemDesignDiagramFixture.withCache();
    private static final String REQUEST_ID_KEY = "requestId";

    @Autowired
    private SystemDesignAnswerService answerService;
    @Autowired
    private SystemDesignProceedStateStore stateStore;
    @Autowired
    private SystemDesignProceedLock proceedLock;
    @Autowired
    private SystemDesignProceedFailureCounter failureCounter;
    @Autowired
    private SystemDesignInterviewTestSupport interviewTestSupport;
    @Autowired
    private TokenFacadeService tokenFacadeService;
    @Autowired
    private RedisService redisService;
    @Autowired
    private SystemDesignInterviewRepository systemDesignInterviewRepository;
    @Autowired
    private SystemDesignQuestionRepository questionRepository;
    @Autowired
    private SystemDesignAnswerRepository answerRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;

    private static final String FLOW = "system-design";
    private static final String FLOW_TAG = "flow";
    private static final String QUEUE_WAIT_METRIC = "bedrock_flow_queue_wait";
    private static final String DEADLINE_EXPIRED_METRIC = "bedrock_flow_deadline_expired";
    private static final String REJECTED_METRIC = "bedrock_flow_rejected";
    private static final Duration DEADLINE = AsyncConfig.BEDROCK_FLOW_START_DEADLINE;
    private static final long CONCURRENT_TASK_TIMEOUT_MILLIS = 10_000;

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private SystemDesignAnswerAsyncService asyncService;
    private Logger failureCounterLogger;
    private ListAppender<ILoggingEvent> failureCounterLogs;

    // 질문 PK가 순번과, 면접 id가 질문 순번(1~6)과 우연히 같아지지 않게 다른 회원의 기록을 먼저 둔다.
    // 상태 키를 PK나 다른 id로 만들면 순번으로 찾는 단정이 실패한다.
    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
        asyncService = assemble(new CallerRunsTaskExecutor());
        failureCounterLogger = (Logger) LoggerFactory.getLogger(SystemDesignProceedFailureCounter.class);
        failureCounterLogs = new ListAppender<>();
        failureCounterLogs.start();
        failureCounterLogger.addAppender(failureCounterLogs);
    }

    @AfterEach
    void tearDown() {
        failureCounterLogger.detachAppender(failureCounterLogs);
    }

    @Test
    void 채점에_성공하면_COMPLETED이고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(draft.answerCommand()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", "다듬은 3번 질문이에요."));
        String lockValue = proceedLock.acquire(member.getId());

        // when
        asyncService.submit(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.COMPLETED),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty(),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readQuestion(systemDesignInterview, 3).getContent()).isEqualTo("다듬은 3번 질문이에요."),
                () -> assertThat(readTokenCount(member)).isEqualTo(5),
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateEnd(any())
        );
    }

    @Test
    void 여섯_번째_답변은_L3를_부르고_면접을_끝낸다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 6);
        given(systemDesignAnswerBedrockClient.evaluateEnd(draft.endCommand())).willReturn(endEvaluation());
        String lockValue = proceedLock.acquire(member.getId());

        // when
        asyncService.submit(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 6))
                        .contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readInterviewState(systemDesignInterview)).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isNotNull(),
                () -> assertThat(readAnswer(systemDesignInterview, 6).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readTokenCount(member)).isZero(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty(),
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any())
        );
    }

    @Test
    void LLM이_실패하면_LLM_FAILED이고_저장도_차감도_없으며_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("시스템 설계 답변 평가 호출에 실패했습니다."));
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 6);
        assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2)).contains(InterviewProceedState.LLM_FAILED);
    }

    @Test
    void LLM_호출에서_예상하지_못한_예외가_나도_LLM_FAILED이고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any())).willThrow(new IllegalStateException("예상하지 못한 오류"));
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 6);
        assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2)).contains(InterviewProceedState.LLM_FAILED);
    }

    // 답변 전 검증과 차감 사이에 다른 탭이 마지막 토큰을 써 버린 경우다.
    @Test
    void 차감할_때_토큰이_모자라면_LLM_FAILED이고_아무것도_남지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        willAnswer(invocation -> {
            tokenFacadeService.useTokens(member.getId(), 1);
            return new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", "다듬은 3번 질문이에요.");
        }).given(systemDesignAnswerBedrockClient).evaluateAnswer(any());
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 0);
        assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2)).contains(InterviewProceedState.LLM_FAILED);
    }

    @Test
    void 마지막_답변을_차감할_때_토큰이_모자라면_LLM_FAILED이고_면접이_끝나지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 6);
        willAnswer(invocation -> {
            tokenFacadeService.useTokens(member.getId(), 1);
            return endEvaluation();
        }).given(systemDesignAnswerBedrockClient).evaluateEnd(any());
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 6))
                        .contains(InterviewProceedState.LLM_FAILED),
                () -> assertThat(readInterviewState(systemDesignInterview)).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isNull(),
                () -> assertThat(answerRepository.findByQuestion(readQuestion(systemDesignInterview, 6))).isEmpty(),
                () -> assertThat(readMemberScore(member)).isZero(),
                () -> assertThat(readTokenCount(member)).isZero(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty()
        );
    }

    @Test
    void 실행기가_거절하면_LLM_FAILED이고_락을_풀고_예외를_던지지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        SystemDesignAnswerAsyncService rejectingService = assemble(new RejectingTaskExecutor());
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> rejectingService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 6);
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.LLM_FAILED),
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any()),
                () -> assertThat(meterRegistry.get(REJECTED_METRIC).tag(FLOW_TAG, FLOW).counter().count()).isOne()
        );
    }

    // 기존 V2는 LLM_PENDING 기록이 try 밖이라 이때 락이 TTL(5분)까지 남는다.
    @Test
    void LLM_PENDING_기록이_실패해도_락을_풀고_예외를_던지지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        String lockValue = proceedLock.acquire(member.getId());
        String stateKey = SystemDesignProceedStateStore.createKey(interviewIdOf(systemDesignInterview), 2);
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(stateKey, StringCodec.INSTANCE);

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 6);
        assertAll(
                () -> assertThat(redisTemplate.hasKey(stateKey)).isFalse(),
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any())
        );
    }

    @Test
    void 락_해제가_실패해도_상태는_COMPLETED다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", null));
        String lockValue = proceedLock.acquire(member.getId());
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getScript(StringCodec.INSTANCE);

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readTokenCount(member)).isEqualTo(5),
                // 해제가 실제로 실패해 키가 남아 있다. 남은 키는 TTL이 지나면 사라진다.
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).contains(lockValue)
        );
    }

    // 요청이 몰려 제출 뒤 시작 마감 안에 시작하지 못한 채점은 LLM을 부르지 않는다. 폴링 한도를 넘긴 낡은 채점에 LLM을 쓰지 않고 실패로
    // 끝내 다시 내게 한다. 저장·차감이 없고 락은 워커가 한 번 푼다. 실패 횟수는 원인 DEADLINE으로 센다.
    @Test
    void 마감을_넘겨_시작한_채점은_LLM을_부르지_않고_LLM_FAILED로_끝나고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertNothingSaved(systemDesignInterview, member, 6);
        assertAll(
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any()),
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.LLM_FAILED),
                () -> assertThat(redissonClient.getBucket(SystemDesignProceedStateStore.createKey(interviewId, 2),
                        StringCodec.INSTANCE).remainTimeToLive()).isGreaterThan(Duration.ofSeconds(290).toMillis()),
                () -> assertThat(readFailCount(interviewId, 2)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewId, 2, ProceedFailureCause.DEADLINE)).isEqualTo("1"),
                () -> assertThat(meterRegistry.get(DEADLINE_EXPIRED_METRIC).tag(FLOW_TAG, FLOW).counter().count())
                        .isOne()
        );
    }

    /**
     * 큐에서 진행 락 TTL(5분)보다 오래 기다린 채점은 그사이 락이 풀려 다시 낸 제출이 락을 잡았을 수 있다. 마감으로 끝나는 앞 채점이 상태를
     * LLM_FAILED로 덮고 실패 횟수를 늘리면, 다시 낸 제출이 채점 중인데 실패로 보이고 그 제출의 연속 실패가 거짓으로 오른다. 진행 락이 아직 이
     * 제출의 값일 때만 실패를 쓰고 센다. 락 만료와 다시 낸 제출은 락 키를 다른 값으로 바꾸고 상태를 LLM_PENDING으로 두어 흉내 낸다. 다시 낸
     * 제출 앞의 실패 1번(LLM)은 그대로 남아야 한다.
     */
    @Test
    void 마감을_넘긴_앞_채점은_그사이_다시_낸_제출이_락을_잡았으면_그_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));
        String retriedLockValue = UUID.randomUUID().toString();
        redisService.deleteKey(lockKeyOf(member));
        redisService.acquireLockWithValue(lockKeyOf(member), retriedLockValue, Duration.ofMinutes(5));
        failureCounter.recordFailure(interviewId, 2, member.getId(), ProceedFailureCause.LLM);
        stateStore.markPending(interviewId, 2);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any()),
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.LLM_PENDING),
                () -> assertThat(readFailCount(interviewId, 2)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewId, 2, ProceedFailureCause.DEADLINE)).isNull(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).contains(retriedLockValue)
        );
    }

    // 다시 낸 제출이 답을 저장하고(실패 횟수를 지우고 COMPLETED) 락까지 풀었으면 앞 채점은 빈 락을 본다. 빈 락도 이 제출의 락이 아니다.
    @Test
    void 마감을_넘긴_앞_채점은_락이_비었으면_다시_낸_제출이_끝낸_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));
        redisService.deleteKey(lockKeyOf(member));
        stateStore.markCompleted(interviewId, 2);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any()),
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readFailCount(interviewId, 2)).isNull(),
                () -> assertThat(readFailCauseCount(interviewId, 2, ProceedFailureCause.DEADLINE)).isNull()
        );
    }

    // 락을 보며 쓰는 스크립트가 Redis 오류로 실패하면 누구의 상태였는지 몰라 실패 횟수를 세지 않고, 일반 실패 경로(무조건 LLM_FAILED와 LLM
    // 원인)로 넘어가 다시 낸 제출의 상태와 횟수를 바꾸지도 않는다.
    @Test
    void 마감_실패를_락을_보며_쓰다_Redis가_실패해도_다시_낸_제출의_상태와_실패_횟수를_건드리지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));
        String retriedLockValue = UUID.randomUUID().toString();
        redisService.deleteKey(lockKeyOf(member));
        redisService.acquireLockWithValue(lockKeyOf(member), retriedLockValue, Duration.ofMinutes(5));
        failureCounter.recordFailure(interviewId, 2, member.getId(), ProceedFailureCause.LLM);
        stateStore.markPending(interviewId, 2);
        AtomicBoolean twoKeyScriptFailed = failTwoKeyScripts();

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> assertThat(twoKeyScriptFailed).isTrue(),
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.LLM_PENDING),
                () -> assertThat(readFailCount(interviewId, 2)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewId, 2, ProceedFailureCause.LLM)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewId, 2, ProceedFailureCause.DEADLINE)).isNull(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).contains(retriedLockValue)
        );
    }

    // 6번째 답변도 같은 시작 마감(5초)이다. 마감을 넘기면 L3를 부르지 않아 면접을 끝내지 않고, 다시 내면 처음부터 채점한다.
    @Test
    void 마감을_넘겨_시작한_여섯_번째_답변은_L3를_부르지_않고_면접을_끝내지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 6);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateEnd(any()),
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 6))
                        .contains(InterviewProceedState.LLM_FAILED),
                () -> assertThat(readInterviewState(systemDesignInterview)).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readTokenCount(member)).isOne(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty()
        );
    }

    // 경계: 기다린 시간이 정확히 시작 마감이면 마감 안이다(넘었을 때만 끊는다).
    @Test
    void 마감까지만_기다린_채점은_그대로_LLM을_부른다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(draft.answerCommand()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", "다듬은 3번 질문이에요."));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));

        // when
        clock.add(DEADLINE);
        executor.runAll();

        // then
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readTokenCount(member)).isEqualTo(5)
        );
    }

    // 실제 실행기에서 스레드가 모두 바빠 큐에서 기다리다 마감을 넘긴 채점은, 배포로 실행기를 닫을 때 큐에서 꺼내 LLM 없이 바로 끝낸다.
    // 종료 대기(작업이 끝나기를 기다림) 동안 낡은 채점에 LLM을 부르지 않는다.
    @Test
    void 스레드가_모두_바빠_큐에서_마감을_넘긴_채점은_종료할_때_LLM_없이_끝난다() throws InterruptedException {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationMillis(CONCURRENT_TASK_TIMEOUT_MILLIS);
        executor.initialize();
        CountDownLatch busyStarted = new CountDownLatch(1);
        CountDownLatch busyReleased = new CountDownLatch(1);
        try {
            executor.execute(() -> {
                busyStarted.countDown();
                awaitQuietly(busyReleased);
            });
            assertThat(busyStarted.await(CONCURRENT_TASK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
            assemble(executor).submit(draft, proceedLock.acquire(member.getId()));
            assertThat(executor.getQueueSize()).isOne();

            // when
            clock.add(DEADLINE.plusMillis(1));
            busyReleased.countDown();
        } finally {
            busyReleased.countDown();
            executor.shutdown();
        }

        // then
        assertNothingSaved(systemDesignInterview, member, 6);
        assertAll(
                () -> verify(systemDesignAnswerBedrockClient, never()).evaluateAnswer(any()),
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.LLM_FAILED)
        );
    }

    @Test
    void 마감을_넘기면_흐름과_기다린_시간을_ERROR로_한_줄_남긴다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));
        Logger workerLogger = (Logger) LoggerFactory.getLogger(SystemDesignAnswerAsyncService.class);
        ListAppender<ILoggingEvent> workerLogs = new ListAppender<>();
        workerLogs.start();
        workerLogger.addAppender(workerLogs);
        try {
            // when
            clock.add(DEADLINE.plusMillis(1));
            executor.runAll();

            // then
            assertThat(workerLogs.list.stream()
                    .filter(event -> event.getLevel() == Level.ERROR)
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList())
                    .singleElement()
                    .satisfies(message -> assertThat(message).contains("flow: " + FLOW,
                            "interviewId: " + interviewIdOf(systemDesignInterview), "questionOrder: 2",
                            "waitedMillis: " + DEADLINE.plusMillis(1).toMillis()));
        } finally {
            workerLogger.detachAppender(workerLogs);
        }
    }

    // 큐 대기는 폴링 시간과 상태 TTL을 먹지만 LLM 호출 시간에는 들지 않는다. 워커가 시작할 때 기다린 시간을 흐름 태그로 남긴다.
    @Test
    void 큐에서_기다린_시간을_흐름_태그로_잰다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(draft.answerCommand()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", "다듬은 3번 질문이에요."));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).submit(draft, proceedLock.acquire(member.getId()));

        // when
        clock.add(Duration.ofSeconds(2));
        executor.runAll();

        // then
        assertAll(
                () -> assertThat(meterRegistry.get(QUEUE_WAIT_METRIC).tag(FLOW_TAG, FLOW).timer()
                        .totalTime(TimeUnit.MILLISECONDS)).isEqualTo(2_000),
                () -> assertThat(meterRegistry.get(QUEUE_WAIT_METRIC).tag(FLOW_TAG, FLOW).timer().count()).isOne()
        );
    }

    // 저장 트랜잭션(답변·다음 질문·차감)이 커밋된 뒤 토큰 락 해제만 실패한 경우다. 결과와 차감은 이미 함께 커밋됐으므로 실패가 아니다.
    // 실패로 적으면 그 질문의 연속 실패 횟수가 거짓으로 오른다.
    @Test
    void 차감_뒤_락_해제가_실패해도_실패_횟수가_오르지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(draft.answerCommand()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", "다듬은 3번 질문이에요."));
        String lockValue = proceedLock.acquire(member.getId());
        raceTestSupport.failLockReleaseOnce(CodeReviewRaceTestSupport.tokenLockKey(member.getId()));

        // when
        asyncService.submit(draft, lockValue);

        // then
        assertAll(
                () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                        .contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readTokenCount(member)).isEqualTo(5),
                () -> assertThat(readFailCount(interviewIdOf(systemDesignInterview), 2)).isNull(),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty()
        );
    }

    // 저장·차감을 커밋한 뒤 COMPLETED 기록만 실패한 경우다. 폴링은 DB를 먼저 보므로 저장된 답변을 COMPLETED로 준다.
    @Test
    void 완료_기록이_실패해도_답변은_저장돼_있고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", null));
        String lockValue = proceedLock.acquire(member.getId());
        String stateKey = SystemDesignProceedStateStore.createKey(interviewId, 2);
        AtomicInteger stateWrites = new AtomicInteger();
        willAnswer(invocation -> {
            if (stateWrites.getAndIncrement() == 0) {
                return invocation.callRealMethod();
            }
            throw new IllegalStateException("Redis 연결이 끊겼어요.");
        }).given(redissonClient).getBucket(stateKey, StringCodec.INSTANCE);

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertAll(
                () -> assertThat(stateWrites).hasValueGreaterThan(1),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readTokenCount(member)).isEqualTo(5),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty(),
                () -> assertThat(answerService.findAnswerResult(interviewId, member.getId(), 2))
                        .isInstanceOf(SystemDesignAnswerCompletedResponse.class)
        );
    }

    // 같은 입력이 거듭 실패하는 경우(마지막 답변 평가의 잘림 반복 등)를 운영에서 알아채게 한다. 사용자는 지금처럼 다시 낼 수 있다.
    @Test
    void 같은_질문의_채점이_세_번_연달아_실패하면_세_번째부터_반복_실패_ERROR를_남기고_사용자_동작은_같다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("시스템 설계 답변 평가 호출에 실패했습니다."));

        // when
        for (int attempt = 1; attempt <= 3; attempt++) {
            asyncService.submit(draft, proceedLock.acquire(member.getId()));
        }

        // then
        assertNothingSaved(systemDesignInterview, member, 6);
        assertAll(
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.LLM_FAILED),
                () -> assertThat(readFailCount(interviewId, 2)).isEqualTo("3"),
                () -> assertThat(repeatedFailureMessages()).singleElement().satisfies(message -> assertThat(message)
                        .contains("interviewId: " + interviewId, "questionOrder: 2", "memberId: " + member.getId(),
                                "failCount: 3"))
        );
    }

    // 제출이 실패해도(큐 포화) 그 질문은 LLM_FAILED가 되므로 같이 센다.
    @Test
    void 실행기가_거절해도_그_질문의_실패로_센다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        SystemDesignAnswerAsyncService rejectingService = assemble(new RejectingTaskExecutor());

        // when
        rejectingService.submit(draft, proceedLock.acquire(member.getId()));

        // then
        assertAll(
                () -> assertThat(readFailCount(interviewIdOf(systemDesignInterview), 2)).isEqualTo("1"),
                () -> assertThat(readFailCauseCount(interviewIdOf(systemDesignInterview), 2,
                        ProceedFailureCause.REJECTED)).isEqualTo("1")
        );
    }

    @Test
    void 채점에_성공하면_그_질문의_실패_횟수를_지운다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("시스템 설계 답변 평가 호출에 실패했습니다."))
                .willThrow(new ExternalApiException("시스템 설계 답변 평가 호출에 실패했습니다."))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", null));
        asyncService.submit(draft, proceedLock.acquire(member.getId()));
        asyncService.submit(draft, proceedLock.acquire(member.getId()));
        String failCountAfterFailures = readFailCount(interviewId, 2);

        // when
        asyncService.submit(draft, proceedLock.acquire(member.getId()));

        // then
        assertAll(
                () -> assertThat(failCountAfterFailures).isEqualTo("2"),
                () -> assertThat(redisTemplate.hasKey(SystemDesignProceedFailureCounter.createKey(interviewId, 2)))
                        .isFalse(),
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(repeatedFailureMessages()).isEmpty()
        );
    }

    // 실패 횟수 기록은 Redis 오류를 삼킨다. 그래도 LLM_FAILED 기록과 락 해제는 그대로 일어나야 한다.
    @Test
    void 실패_횟수_기록이_Redis_오류로_실패해도_LLM_FAILED를_남기고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("시스템 설계 답변 평가 호출에 실패했습니다."));
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getAtomicLong(SystemDesignProceedFailureCounter.createKey(interviewId, 2));
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertNothingSaved(systemDesignInterview, member, 6);
        assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.LLM_FAILED);
    }

    // 성공한 뒤 실패 횟수를 지우다 Redis가 실패해도 채점 실패로 바꾸지 않는다. 남은 키는 1시간 뒤 사라진다.
    @Test
    void 실패_횟수_삭제가_Redis_오류로_실패해도_채점은_COMPLETED이고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = interviewIdOf(systemDesignInterview);
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        given(systemDesignAnswerBedrockClient.evaluateAnswer(any()))
                .willReturn(new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", null));
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getKeys();
        String lockValue = proceedLock.acquire(member.getId());

        // when & then
        assertThatCode(() -> asyncService.submit(draft, lockValue)).doesNotThrowAnyException();
        assertAll(
                () -> assertThat(stateStore.find(interviewId, 2)).contains(InterviewProceedState.COMPLETED),
                () -> assertThat(readAnswer(systemDesignInterview, 2).getAnswerRank()).isEqualTo(A),
                () -> assertThat(readTokenCount(member)).isEqualTo(5),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty()
        );
    }

    @Test
    void 워커는_제출한_스레드의_MDC를_이어_쓰고_끝나면_지운다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        AtomicReference<String> requestIdInWorker = new AtomicReference<>();
        AtomicReference<String> leftoverInWorker = new AtomicReference<>();
        AtomicReference<Thread> workerThread = new AtomicReference<>();
        willAnswer(invocation -> {
            requestIdInWorker.set(MDC.get(REQUEST_ID_KEY));
            leftoverInWorker.set(MDC.get(SeparateThreadTaskExecutor.LEFTOVER_KEY));
            workerThread.set(Thread.currentThread());
            return new SystemDesignAnswerEvaluation(A, "단축 키 충돌 처리가 분명해요.", null);
        }).given(systemDesignAnswerBedrockClient).evaluateAnswer(any());
        SeparateThreadTaskExecutor executor = new SeparateThreadTaskExecutor();
        SystemDesignAnswerAsyncService separateThreadService = assemble(executor);
        String lockValue = proceedLock.acquire(member.getId());
        MDC.put(REQUEST_ID_KEY, "request-17");
        try {
            // when
            separateThreadService.submit(draft, lockValue);

            // then
            assertAll(
                    () -> assertThat(workerThread.get()).isNotNull().isNotSameAs(Thread.currentThread()),
                    () -> assertThat(requestIdInWorker.get()).isEqualTo("request-17"),
                    () -> assertThat(leftoverInWorker.get()).isNull(),
                    () -> assertThat(executor.mdcAfterTask()).isNullOrEmpty(),
                    () -> assertThat(MDC.get(REQUEST_ID_KEY)).isEqualTo("request-17"),
                    () -> assertThat(stateStore.find(interviewIdOf(systemDesignInterview), 2))
                            .contains(InterviewProceedState.COMPLETED)
            );
        } finally {
            MDC.clear();
        }
    }

    private SystemDesignAnswerAsyncService assemble(ThreadPoolTaskExecutor executor) {
        return new SystemDesignAnswerAsyncService(answerService, systemDesignAnswerBedrockClient, stateStore,
                failureCounter, proceedLock, executor, meterRegistry);
    }

    // 키 두 개(진행 락, 상태)를 받는 스크립트만 Redis 오류로 실패시킨다. 락 해제처럼 키가 하나인 스크립트는 그대로 돈다. 실패시켰는지 돌려준다.
    private AtomicBoolean failTwoKeyScripts() {
        AtomicBoolean failed = new AtomicBoolean();
        willAnswer(invocation -> {
            RScript script = (RScript) invocation.callRealMethod();
            return Proxy.newProxyInstance(RScript.class.getClassLoader(), new Class<?>[]{RScript.class},
                    (proxy, method, args) -> {
                        if ("eval".equals(method.getName()) && args != null && args.length > 3
                                && args[3] instanceof List<?> keys && keys.size() == 2) {
                            failed.set(true);
                            throw new org.redisson.client.RedisException("주입한 Redis 오류");
                        }
                        try {
                            return method.invoke(script, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }).given(redissonClient).getScript(StringCodec.INSTANCE);
        return failed;
    }

    private String readFailCount(Long interviewId, int questionOrder) {
        return (String) redissonClient.getBucket(SystemDesignProceedFailureCounter.createKey(interviewId,
                questionOrder), StringCodec.INSTANCE).get();
    }

    private String readFailCauseCount(Long interviewId, int questionOrder, ProceedFailureCause cause) {
        return (String) redissonClient.getBucket(SystemDesignProceedFailureCounter.createCauseKey(interviewId,
                questionOrder, cause), StringCodec.INSTANCE).get();
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(CONCURRENT_TASK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private List<String> repeatedFailureMessages() {
        return failureCounterLogs.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("반복 실패"))
                .toList();
    }

    private SystemDesignAnswerDraft prepare(SystemDesignInterview systemDesignInterview, Member member,
                                            int questionOrder) {
        return answerService.prepare(interviewIdOf(systemDesignInterview), member.getId(), questionOrder,
                ANSWER_CONTENT, SUBMITTED_DIAGRAM);
    }

    private static SystemDesignEndEvaluation endEvaluation() {
        Map<String, Boolean> metByPointCode = new LinkedHashMap<>();
        for (EvaluationPoint point : SystemDesignProblemContextFixture.URL_SHORTENER_EVALUATION_POINTS) {
            metByPointCode.put(point.code(), true);
        }
        return new SystemDesignEndEvaluation(A, "301과 302를 근거와 함께 비교했어요.", "강점: 근거가 분명해요.", metByPointCode);
    }

    // 1번 답변만 저장된 면접에 2번 답변을 낸 경우: 답변·다음 질문·단계·다이어그램·토큰이 그대로이고 락이 풀려 있다.
    private void assertNothingSaved(SystemDesignInterview systemDesignInterview, Member member,
                                    int expectedTokenCount) {
        assertAll(
                () -> assertThat(answerRepository.findByQuestionIn(readQuestions(systemDesignInterview))).hasSize(1),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(2),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getStage())
                        .isEqualTo(SystemDesignStage.HIGH_LEVEL),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getCurrentDiagram())
                        .isNotEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(readTokenCount(member)).isEqualTo(expectedTokenCount),
                () -> assertThat(redisService.get(lockKeyOf(member), String.class)).isEmpty()
        );
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private static Long interviewIdOf(SystemDesignInterview systemDesignInterview) {
        return systemDesignInterview.getInterview().getId();
    }

    private static String lockKeyOf(Member member) {
        return InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
    }

    private List<SystemDesignQuestion> readQuestions(SystemDesignInterview systemDesignInterview) {
        return questionRepository.findBySystemDesignInterviewOrderByQuestionOrderAsc(systemDesignInterview);
    }

    private SystemDesignQuestion readQuestion(SystemDesignInterview systemDesignInterview, int questionOrder) {
        return questionRepository.findBySystemDesignInterviewAndQuestionOrder(systemDesignInterview, questionOrder)
                .orElseThrow();
    }

    private SystemDesignAnswer readAnswer(SystemDesignInterview systemDesignInterview, int questionOrder) {
        return answerRepository.findByQuestion(readQuestion(systemDesignInterview, questionOrder)).orElseThrow();
    }

    private SystemDesignInterview readSystemDesignInterview(SystemDesignInterview systemDesignInterview) {
        return systemDesignInterviewRepository.findById(systemDesignInterview.getId()).orElseThrow();
    }

    private InterviewState readInterviewState(SystemDesignInterview systemDesignInterview) {
        return interviewRepository.findById(interviewIdOf(systemDesignInterview)).orElseThrow().getInterviewState();
    }

    private int readTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount();
    }

    private int readMemberScore(Member member) {
        return memberRepository.findById(member.getId()).orElseThrow().getScore();
    }

    // 큐가 가득 찬 실행기처럼 제출을 거절한다.
    private static class RejectingTaskExecutor extends ThreadPoolTaskExecutor {

        @Override
        public void execute(Runnable task) {
            throw new TaskRejectedException("작업 큐가 가득 찼습니다.");
        }
    }

    /**
     * 제출한 작업을 새 스레드에서 실행하고 끝날 때까지 기다린다. 풀의 스레드처럼 이전 작업이 남긴 MDC 값을 먼저 넣어 두고,
     * 작업이 끝난 뒤 그 스레드의 MDC를 남긴다.
     */
    private static class SeparateThreadTaskExecutor extends ThreadPoolTaskExecutor {

        private static final String LEFTOVER_KEY = "leftover";

        private final AtomicReference<Map<String, String>> mdcAfterTask = new AtomicReference<>();

        @Override
        public void execute(Runnable task) {
            Thread worker = new Thread(() -> {
                MDC.put(LEFTOVER_KEY, "이전 작업의 값");
                task.run();
                mdcAfterTask.set(MDC.getCopyOfContextMap());
            });
            worker.start();
            try {
                worker.join(TimeUnit.SECONDS.toMillis(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        private Map<String, String> mdcAfterTask() {
            return mdcAfterTask.get();
        }
    }
}
