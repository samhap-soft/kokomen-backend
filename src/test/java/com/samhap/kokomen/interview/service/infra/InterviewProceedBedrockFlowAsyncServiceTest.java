package com.samhap.kokomen.interview.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.answer.repository.AnswerRepository;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.fixture.answer.AnswerFixtureBuilder;
import com.samhap.kokomen.global.config.AsyncConfig;
import com.samhap.kokomen.global.dto.ClientIp;
import com.samhap.kokomen.global.fixture.async.CallerRunsTaskExecutor;
import com.samhap.kokomen.global.fixture.async.ManualTaskExecutor;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.interview.BedrockResponseFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.QuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.RootQuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.Question;
import com.samhap.kokomen.interview.domain.RootQuestion;
import com.samhap.kokomen.interview.external.dto.response.SupertoneResponse;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.QuestionRepository;
import com.samhap.kokomen.interview.repository.RootQuestionRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.core.InterviewProceedService;
import com.samhap.kokomen.interview.service.question.QuestionService;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.interview.tool.QuestionAndAnswers;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScript;
import org.redisson.client.codec.StringCodec;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class InterviewProceedBedrockFlowAsyncServiceTest extends BaseTest {

    private static final int MAX_QUESTION_COUNT = 3;

    @Autowired
    private InterviewProceedService interviewProceedService;
    @Autowired
    private QuestionService questionService;
    @Autowired
    private TokenFacadeService tokenFacadeService;
    @Autowired
    private RedisService redisService;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private QuestionRepository questionRepository;
    @Autowired
    private AnswerRepository answerRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private RootQuestionRepository rootQuestionRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;

    private static final String FLOW_TAG = "flow";
    private static final String DEADLINE_EXPIRED_METRIC = "bedrock_flow_deadline_expired";
    private static final String REJECTED_METRIC = "bedrock_flow_rejected";
    private static final Duration DEADLINE = AsyncConfig.BEDROCK_FLOW_START_DEADLINE;

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private InterviewProceedBedrockFlowAsyncService asyncService;

    /**
     * 제출한 태스크를 호출 스레드에서 바로 실행하는 executor로 서비스를 수동 조립한다. 메서드가 반환되면 진행 상태가
     * 확정되므로 비동기 완료를 기다리지 않는다. Bedrock 클라이언트는 BaseTest의 목을 그대로 넘기고, 음성 생성은
     * 실제 QuestionService가 BaseTest의 SupertoneClient·S3Client 목을 거쳐 수행한다.
     */
    @BeforeEach
    void setUpAsyncService() {
        asyncService = assemble(new CallerRunsTaskExecutor());
        given(answerFeedbackBedrockClient.requestAnswerFeedback(any(), any())).willReturn("답변 피드백입니다.");
    }

    @Test
    void 음성_생성_뒤_음성_토큰_차감에_실패해도_TTS_FAILED로_기록하지_않는다() {
        // given - 답변 토큰을 차감하면 음성 토큰을 차감할 토큰이 남지 않는다
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        given(supertoneClient.request(any())).willReturn(new SupertoneResponse(new byte[0]));
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.VOICE, 1);

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertThat(proceedState).isEqualTo(InterviewProceedState.COMPLETED);
        verify(supertoneClient, times(1)).request(any());
        assertThat(questionRepository.countByInterview(curQuestion.getInterview())).isEqualTo(3);
        assertThat(readFreeTokenCount(member)).isZero();
    }

    @Test
    void 음성_생성에_실패하면_TTS_FAILED로_기록하고_음성_토큰을_차감하지_않는다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        given(supertoneClient.request(any())).willThrow(new RuntimeException("음성 생성 실패"));
        Member member = saveMemberWithTokens(2);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.VOICE, 1);

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertThat(proceedState).isEqualTo(InterviewProceedState.TTS_FAILED);
        assertThat(readFreeTokenCount(member)).isEqualTo(1);
    }

    @Test
    void 음성_면접에서_다음_질문이_이어지면_답변_전에_검증한_만큼_차감한다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        given(supertoneClient.request(any())).willReturn(new SupertoneResponse(new byte[0]));
        Member member = saveMemberWithTokens(InterviewMode.VOICE.calculateRequiredTokenCountToAnswer(true));
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.VOICE, 1);

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertThat(proceedState).isEqualTo(InterviewProceedState.COMPLETED);
        verify(supertoneClient, times(1)).request(any());
        assertThat(readFreeTokenCount(member)).isZero();
    }

    @Test
    void 음성_면접의_마지막_답변은_음성을_만들지_않고_답변_전에_검증한_만큼_차감한다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildEnd());
        Member member = saveMemberWithTokens(InterviewMode.VOICE.calculateRequiredTokenCountToAnswer(false));
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.VOICE, MAX_QUESTION_COUNT - 1);

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertThat(proceedState).isEqualTo(InterviewProceedState.COMPLETED);
        verify(supertoneClient, never()).request(any());
        assertThat(interviewRepository.findById(curQuestion.getInterview().getId()).orElseThrow()
                .getInterviewState()).isEqualTo(InterviewState.FINISHED);
        assertThat(readFreeTokenCount(member)).isZero();
    }

    @Test
    void 텍스트_면접은_음성을_만들지_않고_답변_전에_검증한_만큼_차감한다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        Member member = saveMemberWithTokens(InterviewMode.TEXT.calculateRequiredTokenCountToAnswer(true));
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertThat(proceedState).isEqualTo(InterviewProceedState.COMPLETED);
        verify(supertoneClient, never()).request(any());
        assertThat(readFreeTokenCount(member)).isZero();
    }

    // 저장 트랜잭션(답변·다음 질문·차감)이 커밋된 뒤 토큰 락 해제만 실패한 경우다. 결과와 차감은 이미 함께 커밋됐으므로 진행 상태는
    // COMPLETED다. 실패로 적으면 폴링은 Redis를 먼저 봐 저장된 단계를 LLM_FAILED로 보이고, 다시 낸 답은 "현재 질문이 아니다"로 거절된다.
    @Test
    void 차감_뒤_락_해제가_실패해도_V2_폴링은_COMPLETED다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        raceTestSupport.failLockReleaseOnce(CodeReviewRaceTestSupport.tokenLockKey(member.getId()));

        // when
        InterviewProceedState proceedState = proceed(member, curQuestion);

        // then
        assertAll(
                () -> assertThat(proceedState).isEqualTo(InterviewProceedState.COMPLETED),
                () -> assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent(),
                () -> assertThat(questionRepository.countByInterview(curQuestion.getInterview())).isEqualTo(3),
                () -> assertThat(readFreeTokenCount(member)).isZero()
        );
    }

    // 비회원 면접은 차감할 토큰이 없어 토큰 락을 잡지 않는다. 토큰 락은 회원 id를 키로 쓰므로 비회원 경로가 그 락을 잡으면 키를 만들지 못해
    // 저장이 실패한다.
    @Test
    void 비회원_답변은_토큰_락_없이_저장하고_COMPLETED다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        Question curQuestion = saveCurrentQuestion(null, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();

        // when
        asyncService.proceedInterviewByBedrockFlowAsync(null, createQuestionAndAnswers(interview, curQuestion),
                interview.getId(), "lock:interview:proceed:guest", UUID.randomUUID().toString());

        // then
        String proceedStateKey = InterviewProceedFacadeService.createInterviewProceedStateKey(interview.getId(),
                curQuestion.getId());
        assertAll(
                () -> assertThat(redisService.get(proceedStateKey, String.class))
                        .contains(InterviewProceedState.COMPLETED.name()),
                () -> assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent(),
                () -> verify(redissonClient, never()).getLock(startsWith("lock:token:"))
        );
    }

    // 요청이 몰려 제출 뒤 시작 마감 안에 시작하지 못한 답변 처리는 LLM을 부르지 않고 LLM_FAILED로 끝낸다. 진행 결과를 저장하지 않고
    // 토큰도 그대로이며, 진행 락은 워커가 한 번 푼다.
    @Test
    void 마감을_넘겨_시작한_답변_처리는_LLM을_부르지_않고_LLM_FAILED로_끝나고_락을_푼다() {
        // given
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(), lockKey, lockValue);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(interviewProceedBedrockClient, never()).requestToBedrock(any()),
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.LLM_FAILED),
                () -> assertThat(proceedStateTimeToLive(interview, curQuestion))
                        .isGreaterThan(Duration.ofSeconds(290).toMillis()),
                () -> assertThat(redisService.get(lockKey, String.class)).isEmpty(),
                () -> assertThat(questionRepository.countByInterview(interview)).isEqualTo(2),
                () -> assertThat(readFreeTokenCount(member)).isOne(),
                () -> assertThat(meterRegistry.get(DEADLINE_EXPIRED_METRIC).tag(FLOW_TAG, "interview").counter()
                        .count()).isOne()
        );
    }

    // 비회원 제출의 진행 락은 회원 id가 아니라 IP 키다. 워커는 넘겨받은 락 키로 이 제출의 락인지 본다.
    @Test
    void 비회원의_마감을_넘긴_답변_처리도_이_제출의_락이면_LLM_FAILED를_쓴다() {
        // given
        Question curQuestion = saveCurrentQuestion(null, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createGuestInterviewProceedLockKey(new ClientIp("1.2.3.4"));
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(null, createQuestionAndAnswers(interview, curQuestion),
                interview.getId(), lockKey, lockValue);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(interviewProceedBedrockClient, never()).requestToBedrock(any()),
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.LLM_FAILED),
                () -> assertThat(redisService.get(lockKey, String.class)).isEmpty()
        );
    }

    /**
     * 큐에서 진행 락 TTL(5분)보다 오래 기다린 제출은 그사이 락이 풀려 다시 낸 제출(다른 인스턴스일 수 있다)이 락을 잡고 답을 커밋했을 수 있다.
     * 마감으로 끝나는 앞 제출이 상태를 LLM_FAILED로 덮으면, 폴링은 Redis를 먼저 봐 커밋된 답을 실패로 보이고 다시 내면 400이다. 진행 락이 아직
     * 이 제출의 값일 때만 실패를 쓴다. 락 만료와 다시 낸 제출은 락 키를 다른 값으로 바꾸고 상태를 COMPLETED로 두어 흉내 낸다.
     */
    @Test
    void 마감을_넘긴_앞_제출은_그사이_다시_낸_제출이_락을_잡았으면_그_상태를_덮지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(), lockKey, lockValue);
        String retriedLockValue = takeOverLockWithCompletedRetry(lockKey, interview, curQuestion);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(interviewProceedBedrockClient, never()).requestToBedrock(any()),
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.COMPLETED),
                () -> assertThat(redisService.get(lockKey, String.class)).contains(retriedLockValue)
        );
    }

    // 다른 인스턴스에서 다시 낸 제출이 답을 커밋하고 락까지 풀었으면, 앞 제출은 빈 락을 본다. 빈 락도 이 제출의 락이 아니므로 쓰지 않는다.
    @Test
    void 마감을_넘긴_앞_제출은_락이_비었으면_다시_낸_제출이_커밋한_상태를_덮지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(), lockKey, lockValue);
        takeOverLockWithCompletedRetry(lockKey, interview, curQuestion);
        redisService.deleteKey(lockKey);

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> verify(interviewProceedBedrockClient, never()).requestToBedrock(any()),
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.COMPLETED),
                () -> assertThat(redisService.get(lockKey, String.class)).isEmpty()
        );
    }

    // 락을 보며 쓰는 스크립트가 Redis 오류로 실패해도, 일반 실패 경로(무조건 LLM_FAILED)로 넘어가 다시 낸 제출의 상태를 덮지 않는다.
    @Test
    void 마감_실패를_락을_보며_쓰다_Redis가_실패해도_다시_낸_제출의_상태를_덮지_않는다() {
        // given
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(), lockKey, lockValue);
        String retriedLockValue = takeOverLockWithCompletedRetry(lockKey, interview, curQuestion);
        AtomicBoolean twoKeyScriptFailed = failTwoKeyScripts();

        // when
        clock.add(DEADLINE.plusMillis(1));
        executor.runAll();

        // then
        assertAll(
                () -> assertThat(twoKeyScriptFailed).isTrue(),
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.COMPLETED),
                () -> assertThat(redisService.get(lockKey, String.class)).contains(retriedLockValue)
        );
    }

    // 답변 피드백도 같은 실행기에 내므로 같은 시작 마감을 쓴다. 마감 안에 시작하지 못한 피드백은 LLM 없이 치우고 ERROR와 지표를 남긴다.
    // 그 답변의 피드백은 결과 화면에서 빈다(다시 시도하는 경로가 없다).
    @Test
    void 마감을_넘겨_시작한_답변_피드백은_LLM을_부르지_않고_ERROR와_지표를_남긴다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(),
                InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId()),
                UUID.randomUUID().toString());
        // 답변 처리는 바로 시작해 저장하고, 피드백 작업을 같은 실행기에 낸다.
        executor.runNext();
        Logger workerLogger = (Logger) LoggerFactory.getLogger(InterviewProceedBedrockFlowAsyncService.class);
        ListAppender<ILoggingEvent> workerLogs = new ListAppender<>();
        workerLogs.start();
        workerLogger.addAppender(workerLogs);
        try {
            // when
            clock.add(DEADLINE.plusMillis(1));
            executor.runAll();

            // then
            Answer answer = answerRepository.findByQuestionId(curQuestion.getId()).orElseThrow();
            assertAll(
                    () -> verify(answerFeedbackBedrockClient, never()).requestAnswerFeedback(any(), any()),
                    () -> assertThat(answer.getFeedback()).isNull(),
                    () -> assertThat(readProceedState(interview, curQuestion))
                            .isEqualTo(InterviewProceedState.COMPLETED),
                    () -> assertThat(meterRegistry.get(DEADLINE_EXPIRED_METRIC).tag(FLOW_TAG, "answer-feedback")
                            .counter().count()).isOne(),
                    () -> assertThat(workerLogs.list.stream()
                            .filter(event -> event.getLevel() == Level.ERROR)
                            .map(ILoggingEvent::getFormattedMessage)
                            .toList())
                            .singleElement()
                            .satisfies(message -> assertThat(message).contains("flow: answer-feedback",
                                    "answerId: " + answer.getId(),
                                    "waitedMillis: " + DEADLINE.plusMillis(1).toMillis()))
            );
        } finally {
            workerLogger.detachAppender(workerLogs);
        }
    }

    // 경계: 기다린 시간이 정확히 시작 마감이면 마감 안이다(넘었을 때만 끊는다).
    @Test
    void 마감까지만_기다린_답변_처리는_그대로_LLM을_부른다() {
        // given
        given(interviewProceedBedrockClient.requestToBedrock(any()))
                .willReturn(BedrockResponseFixtureBuilder.builder().buildProceed());
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        ManualTaskExecutor executor = new ManualTaskExecutor();
        assemble(executor).proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(),
                InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId()),
                UUID.randomUUID().toString());

        // when
        clock.add(DEADLINE);
        executor.runNext();

        // then
        assertAll(
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.COMPLETED),
                () -> assertThat(questionRepository.countByInterview(interview)).isEqualTo(3),
                () -> assertThat(readFreeTokenCount(member)).isZero()
        );
    }

    // 큐가 가득 차 실행기가 거절하면 LLM_FAILED를 쓰고 진행 락을 푼 뒤 거절을 다시 던진다(파사드가 받아 204로 답한다).
    @Test
    void 실행기가_거절하면_LLM_FAILED를_쓰고_락을_풀고_거절을_다시_던진다() {
        // given
        Member member = saveMemberWithTokens(1);
        Question curQuestion = saveCurrentQuestion(member, InterviewMode.TEXT, 1);
        Interview interview = curQuestion.getInterview();
        String lockKey = InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
        String lockValue = UUID.randomUUID().toString();
        redisService.acquireLockWithValue(lockKey, lockValue, Duration.ofMinutes(5));
        InterviewProceedBedrockFlowAsyncService rejecting = assemble(new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new TaskRejectedException("큐가 가득 찼어요.");
            }
        });

        // when & then
        assertThatThrownBy(() -> rejecting.proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(), lockKey, lockValue))
                .isInstanceOf(TaskRejectedException.class);
        assertAll(
                () -> assertThat(readProceedState(interview, curQuestion)).isEqualTo(InterviewProceedState.LLM_FAILED),
                () -> assertThat(redisService.get(lockKey, String.class)).isEmpty(),
                () -> verify(interviewProceedBedrockClient, never()).requestToBedrock(any()),
                () -> assertThat(meterRegistry.get(REJECTED_METRIC).tag(FLOW_TAG, "interview").counter().count())
                        .isOne()
        );
    }

    private InterviewProceedBedrockFlowAsyncService assemble(ThreadPoolTaskExecutor executor) {
        return new InterviewProceedBedrockFlowAsyncService(interviewProceedService, questionService,
                tokenFacadeService, interviewProceedBedrockClient, answerFeedbackBedrockClient, redisService, executor,
                meterRegistry);
    }

    private InterviewProceedState proceed(Member member, Question curQuestion) {
        Interview interview = curQuestion.getInterview();
        asyncService.proceedInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), interview.getId(),
                InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId()),
                UUID.randomUUID().toString());
        String proceedStateKey = InterviewProceedFacadeService.createInterviewProceedStateKey(interview.getId(),
                curQuestion.getId());
        return redisService.get(proceedStateKey, String.class)
                .map(InterviewProceedState::valueOf)
                .orElseThrow();
    }

    // 앞 제출의 진행 락이 TTL로 풀리고 다시 낸 제출이 락을 잡아 답을 커밋한 상태(COMPLETED)를 만든다. 다시 낸 제출의 락 값을 돌려준다.
    private String takeOverLockWithCompletedRetry(String lockKey, Interview interview, Question curQuestion) {
        String retriedLockValue = UUID.randomUUID().toString();
        redisService.deleteKey(lockKey);
        redisService.acquireLockWithValue(lockKey, retriedLockValue, Duration.ofMinutes(5));
        redisService.setValue(InterviewProceedFacadeService.createInterviewProceedStateKey(interview.getId(),
                curQuestion.getId()), InterviewProceedState.COMPLETED.name(), Duration.ofSeconds(300));
        return retriedLockValue;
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

    private long proceedStateTimeToLive(Interview interview, Question curQuestion) {
        return redissonClient.getBucket(InterviewProceedFacadeService.createInterviewProceedStateKey(interview.getId(),
                curQuestion.getId()), StringCodec.INSTANCE).remainTimeToLive();
    }

    private InterviewProceedState readProceedState(Interview interview, Question curQuestion) {
        return redisService.get(InterviewProceedFacadeService.createInterviewProceedStateKey(interview.getId(),
                curQuestion.getId()), String.class).map(InterviewProceedState::valueOf).orElseThrow();
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    // 최대 3문항 면접에서 앞의 질문 answeredQuestionCount개에 이미 답했고, 그다음 질문이 현재 질문인 상태를 만든다. member가 null이면
    // 비회원 면접이다.
    private Question saveCurrentQuestion(Member member, InterviewMode interviewMode, int answeredQuestionCount) {
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(member)
                .guestIp(member == null ? "1.2.3.4" : null)
                .rootQuestion(rootQuestion)
                .maxQuestionCount(MAX_QUESTION_COUNT)
                .interviewMode(interviewMode)
                .build());
        for (int i = 0; i < answeredQuestionCount; i++) {
            Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
            answerRepository.save(AnswerFixtureBuilder.builder().question(question).answerRank(AnswerRank.B).build());
        }
        return questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
    }

    private QuestionAndAnswers createQuestionAndAnswers(Interview interview, Question curQuestion) {
        List<Question> questions = questionRepository.findByInterview(interview);
        List<Answer> prevAnswers = answerRepository.findByQuestionIn(questions);
        return new QuestionAndAnswers(questions, prevAnswers, "답변입니다.", curQuestion.getId(), interview);
    }

    private int readFreeTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount();
    }
}
