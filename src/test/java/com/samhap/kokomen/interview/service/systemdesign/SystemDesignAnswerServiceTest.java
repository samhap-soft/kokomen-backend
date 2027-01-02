package com.samhap.kokomen.interview.service.systemdesign;

import static com.samhap.kokomen.answer.domain.AnswerRank.A;
import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.C;
import static com.samhap.kokomen.answer.domain.AnswerRank.D;
import static com.samhap.kokomen.answer.domain.AnswerRank.F;
import static com.samhap.kokomen.interview.domain.systemdesign.SystemDesignRequirementSource.ASSUMED;
import static com.samhap.kokomen.interview.domain.systemdesign.SystemDesignRequirementSource.SEED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseClient;
import com.samhap.kokomen.global.external.bedrock.BedrockConverseProperties;
import com.samhap.kokomen.global.fixture.bedrock.BedrockConversePropertiesFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport.Pause;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignAnswerFixtureBuilder;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignDiagramFixture;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignInterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignInterviewTestSupport;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignProblemContextFixture;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignProblemTestSupport;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignRequirementQuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenPurchaseFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignAnswer;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignConfirmedRequirement;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignDiagram;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignEvaluationResult;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignInterview;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignQuestion;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignRequirementAnswerType;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignRequirementItem;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignRequirementSource;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignStage;
import com.samhap.kokomen.interview.external.SystemDesignAnswerBedrockClient;
import com.samhap.kokomen.interview.external.dto.response.SystemDesignAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.SystemDesignEndEvaluation;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignAnswerRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignEvaluationResultRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignInterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignProblemQuestionRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignQuestionRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignRequirementQuestionRepository;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignAnswerCompletedResponse;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignAnswerPendingResponse;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignAnswerResultResponse;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignConfirmedRequirementResponse;
import com.samhap.kokomen.interview.service.dto.systemdesign.SystemDesignReportResponse;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignAnswerService.SystemDesignAnswerDraft;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.interview.tool.SystemDesignAnswerCommand;
import com.samhap.kokomen.interview.tool.SystemDesignAnswerTurn;
import com.samhap.kokomen.interview.tool.SystemDesignEndCommand;
import com.samhap.kokomen.interview.tool.SystemDesignNextBaseQuestion;
import com.samhap.kokomen.interview.tool.SystemDesignProblemContext.EvaluationPoint;
import com.samhap.kokomen.interview.tool.SystemDesignProblemContext.Requirement;
import com.samhap.kokomen.interview.tool.SystemDesignRequirementTurn;
import com.samhap.kokomen.interview.tool.SystemDesignUserMessages;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.member.service.MemberSchedulerService;
import com.samhap.kokomen.member.service.MemberService;
import com.samhap.kokomen.member.service.dto.ProfileUpdateRequest;
import com.samhap.kokomen.payment.domain.PaymentType;
import com.samhap.kokomen.payment.domain.TosspaymentsStatus;
import com.samhap.kokomen.payment.external.dto.TosspaymentsPaymentResponse;
import com.samhap.kokomen.product.domain.TokenProduct;
import com.samhap.kokomen.token.domain.TokenPurchase;
import com.samhap.kokomen.token.domain.TokenPurchaseState;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.dto.TokenPurchaseRequest;
import com.samhap.kokomen.token.repository.TokenPurchaseRepository;
import com.samhap.kokomen.token.repository.TokenRepository;
import com.samhap.kokomen.token.service.TokenFacadeService;
import com.samhap.kokomen.token.service.TokenService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import tools.jackson.databind.ObjectMapper;

class SystemDesignAnswerServiceTest extends BaseTest {

    private static final int MAX_QUESTION_COUNT = 6;
    private static final String ANSWER_CONTENT = "API 서버 앞에 Redis 캐시를 두고, 캐시에 없을 때만 DB를 읽어요.";
    private static final SystemDesignDiagram SUBMITTED_DIAGRAM = SystemDesignDiagramFixture.withCache();
    private static final String TOTAL_FEEDBACK = "강점: 조회 경로를 캐시로 줄였어요.\n\n보완점: 장애 대응을 더 구체적으로 설명해 보세요.";
    private static final String NOT_CURRENT_QUESTION_MESSAGE = "지금 질문이 아니에요.";
    private static final String INTERVIEW_FINISHED_MESSAGE = "이미 끝난 면접이에요.";
    private static final String QUESTION_NOT_FOUND_MESSAGE = "질문을 찾을 수 없어요.";
    // 회원 단위 토큰 락(@DistributedLock(prefix = "token"))의 Redisson 락 이름. 저장 메서드와 토큰 구매·환불이 같은 락을 잡는다.
    private static final String TOKEN_LOCK_KEY_PREFIX = "lock:token:";
    private static final Duration CONCURRENT_TASK_TIMEOUT = Duration.ofSeconds(10);
    private static final String CHANGED_NICKNAME = "바꾼 닉네임";
    private static final String MEMBER_TABLE = "member";
    private static final String INTERVIEW_TABLE = "interview";
    private static final String TOKEN_TABLE = "token";
    // URL 단축기 숨은 요구사항의 정해 둔 사실
    private static final String DAILY_FACT = "새로 만들어지는 단축 URL은 하루 평균 10만 개 정도예요.";
    private static final String RATIO_FACT = "단축 URL로 접속하는 조회 요청은 생성 요청의 100배쯤 된다고 보면 돼요.";
    private static final String RETENTION_FACT = "단축 URL은 만든 날부터 5년 동안 열려야 하고, 그 뒤에는 지워도 돼요.";
    private static final String CLICK_FACT = "링크별 클릭 수 같은 통계 기능은 이번 범위에서 빼도 돼요.";

    @Autowired
    private SystemDesignAnswerService answerService;
    @Autowired
    private SystemDesignReportService reportService;
    @Autowired
    private SystemDesignProceedStateStore stateStore;
    @Autowired
    private SystemDesignProblemTestSupport problemTestSupport;
    @Autowired
    private SystemDesignInterviewTestSupport interviewTestSupport;
    @Autowired
    private TokenFacadeService tokenFacadeService;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private SystemDesignInterviewRepository systemDesignInterviewRepository;
    @Autowired
    private SystemDesignProblemQuestionRepository problemQuestionRepository;
    @Autowired
    private SystemDesignQuestionRepository questionRepository;
    @Autowired
    private SystemDesignAnswerRepository answerRepository;
    @Autowired
    private SystemDesignRequirementQuestionRepository requirementQuestionRepository;
    @Autowired
    private SystemDesignEvaluationResultRepository evaluationResultRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private MemberService memberService;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;
    @Autowired
    private MySqlPerformanceSchemaProbe performanceSchemaProbe;
    @Autowired
    private TokenPurchaseRepository tokenPurchaseRepository;
    @Autowired
    private MemberSchedulerService memberSchedulerService;

    // 질문 PK가 순번과, 면접 id가 질문 순번(1~6)과 우연히 같아지지 않게 다른 회원의 기록을 먼저 둔다.
    @BeforeEach
    void setUpOtherMemberRecords() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 답변을_저장하면_토큰을_1개_차감한다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 1);

        // when
        answerService.saveAnswer(draft, answerEvaluation(B, "방금 그린 API 서버에서 단축 키를 어떻게 만드나요?"));

        // then
        SystemDesignAnswer answer = readAnswer(systemDesignInterview, 1);
        assertAll(
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(5),
                () -> assertThat(answer.getContent()).isEqualTo(ANSWER_CONTENT),
                () -> assertThat(answer.getAnswerRank()).isEqualTo(B),
                () -> assertThat(answer.getFeedback()).isEqualTo("B 등급 피드백이에요."),
                () -> assertThat(answer.getDiagram()).isEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getCurrentDiagram())
                        .isEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(readQuestions(systemDesignInterview))
                        .extracting(SystemDesignQuestion::getQuestionOrder, SystemDesignQuestion::getStage,
                                SystemDesignQuestion::getContent)
                        .containsExactly(
                                tuple(1, SystemDesignStage.HIGH_LEVEL, readBaseQuestion(systemDesignInterview, 1)),
                                tuple(2, SystemDesignStage.HIGH_LEVEL, "방금 그린 API 서버에서 단축 키를 어떻게 만드나요?"))
        );
    }

    @Test
    void 차감할_때_토큰이_모자라면_답변과_다음_질문이_롤백된다() {
        // given
        Member member = saveMemberWithTokens(0);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignDiagram diagramBefore = readSystemDesignInterview(systemDesignInterview).getCurrentDiagram();
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft, answerEvaluation(A, "다듬은 3번 질문이에요.")))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
        assertAll(
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(1),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(2),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getStage())
                        .isEqualTo(SystemDesignStage.HIGH_LEVEL),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getCurrentDiagram())
                        .isEqualTo(diagramBefore)
                        .isNotEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isZero()
        );
    }

    @Test
    void 마지막_답변에_쓸_토큰이_모자라면_면접을_끝내지_않고_회원_점수도_더하지_않는다() {
        // given
        Member member = saveMemberWithTokens(0, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
        Interview interview = readInterview(systemDesignInterview);
        assertAll(
                () -> assertThat(interview.getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(interview.getFinishedAt()).isNull(),
                () -> assertThat(interview.getTotalScore()).isNull(),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isNull(),
                () -> assertThat(readEvaluationResults(systemDesignInterview)).isEmpty(),
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(5),
                () -> assertThat(readMemberScore(member)).isEqualTo(100)
        );
    }

    /**
     * 면접 종료(interview.evaluate)와 리포트 점수는 엔티티 변경이라 UPDATE가 커밋 때로 미뤄진다. 차감과 저장은 한 트랜잭션이라 그
     * UPDATE가 실패하면 차감도 함께 롤백된다. 종합 피드백 컬럼(VARCHAR 2000)을 넘겨 그 UPDATE를 실패시킨다.
     */
    @Test
    void 면접_종료를_저장하지_못하면_마지막_답변_토큰을_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(1, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        SystemDesignEndEvaluation tooLongTotalFeedback = new SystemDesignEndEvaluation(A, "A 등급 피드백이에요.",
                "가".repeat(Interview.MAX_TOTAL_FEEDBACK_LENGTH + 1), verdicts(5));

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft, tooLongTotalFeedback))
                .hasStackTraceContaining("total_feedback");
        assertAll(
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(1),
                () -> assertThat(readInterview(systemDesignInterview).getInterviewState())
                        .isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isNull(),
                () -> assertThat(readEvaluationResults(systemDesignInterview)).isEmpty(),
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(5),
                () -> assertThat(readMemberScore(member)).isEqualTo(100)
        );
    }

    // 답변을 저장한 뒤 다음 기준 질문을 읽지 못해 실패시킨다. 차감이 저장보다 앞서면 저장하지 못한 답변에도 과금된다.
    @Test
    void 다음_기준_질문을_읽지_못하면_답변_토큰을_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of());
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 1);
        problemQuestionRepository.delete(problemQuestionRepository.findByProblemAndQuestionOrder(
                systemDesignInterview.getProblem(), 2).orElseThrow());

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft, answerEvaluation(B, "다듬은 2번 질문이에요.")))
                .isInstanceOf(IllegalStateException.class);
        assertAll(
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(6),
                () -> assertThat(readAnswers(systemDesignInterview)).isEmpty(),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(1),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getCurrentDiagram())
                        .isNotEqualTo(SUBMITTED_DIAGRAM)
        );
    }

    /**
     * 토큰 구매는 토큰 락을 쥔 채 결제 승인을 기다리고, 승인 뒤 token_purchase INSERT의 FK 검사로 회원 행 S 락을 잡는다. 저장은 트랜잭션을
     * 시작하기 전에 토큰 락을 잡으므로, 구매가 락을 쥔 동안 DB 잠금을 하나도 쥐지 않고 기다린다. 저장이 행 잠금을 쥔 채 토큰 락을 기다리면
     * DB가 모르는 순환이 생겨 토큰 락 대기 시간(3초)이 지나야 풀리고, 그때 마지막 답변이 실패한다.
     */
    @Test
    void 토큰_구매_승인_중에_마지막_답변을_차감해도_면접을_끝낸다() throws InterruptedException {
        // given
        Member member = saveMemberWithTokens(20);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, B, B, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        CountDownLatch confirmStarted = new CountDownLatch(1);
        CountDownLatch confirmReleased = new CountDownLatch(1);
        given(tosspaymentsClient.confirmPayment(any(), any())).willAnswer(invocation -> {
            confirmStarted.countDown();
            confirmReleased.await(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            return createConfirmedTokenPaymentResponse();
        });
        ExecutorService executorService = Executors.newFixedThreadPool(2);
        try {
            Future<?> purchase = executorService.submit(
                    () -> tokenFacadeService.purchaseTokens(member.getId(), createTokenPurchaseRequest()));
            assertThat(confirmStarted.await(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            clearInvocations(redissonClient);

            // when
            Future<?> lastAnswer = executorService.submit(
                    () -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))));
            // 저장이 토큰 락을 요청한 뒤에 그때 쥔 면접 행 잠금을 세고 결제 승인을 끝낸다.
            verify(redissonClient, timeout(CONCURRENT_TASK_TIMEOUT.toMillis()))
                    .getLock(TOKEN_LOCK_KEY_PREFIX + member.getId());
            long interviewLocksWhileWaiting = performanceSchemaProbe.countLocks(INTERVIEW_TABLE,
                    String.valueOf(systemDesignInterview.getInterview().getId()));
            confirmReleased.countDown();

            // then
            assertThat(purchase).succeedsWithin(CONCURRENT_TASK_TIMEOUT);
            assertThat(lastAnswer).succeedsWithin(CONCURRENT_TASK_TIMEOUT);
            assertThat(interviewLocksWhileWaiting).isZero();
        } finally {
            // 단언이 중간에 실패해도 멈춰 둔 결제 승인을 풀고 두 작업이 끝나기를 기다려, 다음 테스트에 쓰기가 남지 않게 한다.
            confirmReleased.countDown();
            executorService.shutdown();
            if (!executorService.awaitTermination(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                executorService.shutdownNow();
            }
        }
        Interview finishedInterview = readInterview(systemDesignInterview);
        assertAll(
                () -> assertThat(finishedInterview.getInterviewState()).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(readMemberScore(member)).isEqualTo(finishedInterview.getTotalScore()),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(19),
                () -> assertThat(readTokenCount(member, TokenType.PAID))
                        .isEqualTo(TokenProduct.TOKEN_10.getTokenCount())
        );
    }

    // 차감과 답변 저장은 한 커밋이다. 차감한 뒤 저장의 커밋이 실패하면(연결 끊김, 장애 조치 등) 답변도 차감도 남지 않는다.
    @Test
    void 답변_저장이_차감_뒤_커밋에_실패하면_답변과_토큰이_그대로다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft, answerEvaluation(A, "다듬은 3번 질문이에요.")))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(6),
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(1),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(2)
        );
    }

    @Test
    void 마지막_답변_저장이_차감_뒤_커밋에_실패하면_면접이_끝나지_않고_토큰과_점수가_그대로다() {
        // given
        Member member = saveMemberWithTokens(1, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(readInterview(systemDesignInterview).getInterviewState())
                        .isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isNull(),
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(5),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(1),
                () -> assertThat(readMemberScore(member)).isEqualTo(100)
        );
    }

    // 커밋에 실패한 단계를 다시 저장하면(워커가 LLM_FAILED를 남기고 사용자가 다시 낸 경우) 그 단계의 토큰은 한 번만 빠진다.
    @Test
    void 커밋에_실패한_단계를_다시_저장하면_토큰을_한_번만_차감한다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        raceTestSupport.failCommitAfterTokenCharge(member.getId());
        SystemDesignAnswerDraft failedDraft = prepare(systemDesignInterview, member, 2);
        assertThatThrownBy(() -> answerService.saveAnswer(failedDraft, answerEvaluation(A, "다듬은 3번 질문이에요.")))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);

        // when
        answerService.saveAnswer(prepare(systemDesignInterview, member, 2), answerEvaluation(A, "다듬은 3번 질문이에요."));

        // then
        assertAll(
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(2),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(3),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(5)
        );
    }

    // 차감과 저장이 한 커밋이므로 저장이 커밋될 때까지 이 회원의 토큰 락을 쥐고 있어야 한다. 커밋 전에 풀면 다음 락 보유자(구매·환불·다른
    // 차감)가 커밋 전의 잔액과 구매 건을 읽는다.
    @Test
    void 저장이_커밋될_때까지_토큰_락을_쥐고_있다() throws Exception {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);
        Pause pause = raceTestSupport.pauseBeforeCommitAfterTokenCharge(member.getId());
        ExecutorService saver = Executors.newSingleThreadExecutor();
        try {
            Future<?> saving = saver.submit(() -> answerService.saveAnswer(draft,
                    answerEvaluation(A, "다듬은 3번 질문이에요.")));
            assertThat(pause.awaitPaused()).isTrue();

            // when
            long tokenLocksBeforeCommit = redissonClient.getKeys()
                    .countExists(CodeReviewRaceTestSupport.tokenLockKey(member.getId()));
            pause.release();

            // then
            assertThat(saving).succeedsWithin(CONCURRENT_TASK_TIMEOUT);
            assertThat(tokenLocksBeforeCommit).isOne();
        } finally {
            pause.release();
            saver.shutdown();
            if (!saver.awaitTermination(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                saver.shutdownNow();
            }
        }
    }

    // 잠금 순서는 결과 행(면접 행 UPDATE 포함) → 회원 행(점수 UPDATE) → 토큰 행이다. 차감 직전에 세워 보면 면접 행과 회원 행은 이미 쓰기
    // 잠금이 걸려 있어야 한다. 결과를 flush하지 않으면 JPQL 점수 UPDATE는 회원 테이블의 대기 변경만 내보내 면접 행 UPDATE가 커밋 때(토큰
    // 뒤)로 밀리고, 점수를 차감 뒤에 더하면 회원 행이 토큰 뒤로 간다.
    @Test
    void 마지막_답변_저장은_차감_직전에_면접_행과_회원_행을_이미_잠갔다() throws Exception {
        // given
        Member member = saveMemberWithTokens(1, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        List<Long> lockCounts = raceTestSupport.countRowLocksAtTokenCharge(member.getId(),
                () -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))),
                INTERVIEW_TABLE, String.valueOf(systemDesignInterview.getInterview().getId()),
                MEMBER_TABLE, String.valueOf(member.getId()));

        // then
        assertThat(lockCounts).allSatisfy(lockCount -> assertThat(lockCount).isPositive());
    }

    /**
     * 웹훅·결제 복구의 토큰 지급은 토큰 락 없이 token_purchase INSERT(FK 검사로 회원 행 S 락) → 유료 토큰 UPDATE 순서로 잠근다. 마지막 답변
     * 저장도 회원 행 → 토큰 행 순서로 잠가야(점수 UPDATE를 차감 앞에) 두 트랜잭션이 엇갈리지 않는다. 지급이 회원 행 S 락을 쥔 동안 저장이 그
     * 행을 기다리게 한 뒤 지급을 끝낸다. 무료 토큰을 0으로 두어 차감이 유료 토큰 행을 잠그게 한다.
     */
    @Test
    void 웹훅_지급이_회원_행_S_락을_쥔_동안_마지막_답변을_저장해도_교착이_없다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(0).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(1).build());
        TokenPurchase usablePurchase = tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                .memberId(member.getId()).purchaseCount(1).state(TokenPurchaseState.USABLE).build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, B, B, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        long grantedPurchaseId = raceTestSupport.runWhileWebhookGrantHoldsMemberRow(member.getId(), 1,
                () -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))));

        // then
        assertAll(
                () -> assertThat(readInterview(systemDesignInterview).getInterviewState())
                        .isEqualTo(InterviewState.FINISHED),
                () -> assertThat(readTokenCount(member, TokenType.PAID)).isOne(),
                () -> assertThat(tokenPurchaseRepository.findById(usablePurchase.getId()).orElseThrow()
                        .getRemainingCount()).isZero(),
                () -> assertThat(tokenPurchaseRepository.findById(grantedPurchaseId).orElseThrow()
                        .getRemainingCount()).isOne()
        );
    }

    /**
     * 자정의 무료 토큰 재충전은 토큰 락 없이 무료 토큰 행 전체를 바꾼다. 답변 저장 트랜잭션은 면접을 처음 읽을 때 스냅숏을 만들므로, 그 뒤
     * 커밋된 재충전을 스냅숏으로 읽고 무료·유료를 나누면 무료 토큰이 있는데도 유료 토큰을 쓰고 환불할 수 있던 구매를 쓴다. 저장을 차감
     * 직전에 세우고 재충전을 커밋시킨 뒤 푼다(저장은 아직 토큰 행을 잠그지 않아 재충전이 기다리지 않는다). 무료 0, 유료 1(환불할 수 있는
     * 구매 1건)에서 시작한다. 스냅숏은 REPEATABLE READ에서만 생긴다(PoolResettingFlywayMigrationStrategy가 마이그레이션 뒤 풀을 비운다).
     */
    @Test
    void 저장하는_사이_자정_무료_토큰_재충전이_커밋되면_유료_토큰이_아니라_무료_토큰을_쓴다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(0).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(1).build());
        TokenPurchase refundablePurchase = tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                .memberId(member.getId()).purchaseCount(1).state(TokenPurchaseState.REFUNDABLE).build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 2);

        // when
        boolean rechargeWaited = raceTestSupport.runWhileTokenChargePaused(member.getId(),
                () -> answerService.saveAnswer(draft, answerEvaluation(A, "다듬은 3번 질문이에요.")),
                () -> memberSchedulerService.rechargeDailyFreeToken(),
                TOKEN_TABLE);

        // then
        TokenPurchase reloadedPurchase = tokenPurchaseRepository.findById(refundablePurchase.getId()).orElseThrow();
        assertAll(
                () -> assertThat(rechargeWaited).isFalse(),
                () -> assertThat(readTokenCount(member, TokenType.FREE))
                        .isEqualTo(TokenService.DAILY_FREE_TOKEN_COUNT - 1),
                () -> assertThat(readTokenCount(member, TokenType.PAID)).isOne(),
                () -> assertThat(reloadedPurchase.getRemainingCount()).isOne(),
                () -> assertThat(reloadedPurchase.isRefundable()).isTrue()
        );
    }

    @Test
    void 세_번째_답변을_저장하면_단계가_DEEP_DIVE이고_다음_질문은_4번이다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 3);

        // when
        answerService.saveAnswer(draft, answerEvaluation(C, "캐시가 먼저 병목이 되면 어떻게 하나요?"));

        // then
        assertAll(
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getStage())
                        .isEqualTo(SystemDesignStage.DEEP_DIVE),
                () -> assertThat(readQuestions(systemDesignInterview))
                        .extracting(SystemDesignQuestion::getQuestionOrder, SystemDesignQuestion::getStage)
                        .containsExactly(
                                tuple(1, SystemDesignStage.HIGH_LEVEL),
                                tuple(2, SystemDesignStage.HIGH_LEVEL),
                                tuple(3, SystemDesignStage.HIGH_LEVEL),
                                tuple(4, SystemDesignStage.DEEP_DIVE)),
                () -> assertThat(readQuestion(systemDesignInterview, 4).getContent())
                        .isEqualTo("캐시가 먼저 병목이 되면 어떻게 하나요?"),
                () -> assertThat(readInterview(systemDesignInterview).getInterviewState())
                        .isEqualTo(InterviewState.IN_PROGRESS)
        );
    }

    @Test
    void 다음_질문은_LLM_문장을_쓰고_null이면_기준_질문을_쓴다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());

        // when
        answerService.saveAnswer(prepare(systemDesignInterview, member, 1),
                answerEvaluation(B, "방금 그린 API 서버에서 단축 키를 어떻게 만드나요?"));
        answerService.saveAnswer(prepare(systemDesignInterview, member, 2), answerEvaluation(B, null));

        // then
        assertAll(
                () -> assertThat(readQuestion(systemDesignInterview, 2).getContent())
                        .isEqualTo("방금 그린 API 서버에서 단축 키를 어떻게 만드나요?"),
                () -> assertThat(readQuestion(systemDesignInterview, 3).getContent())
                        .isEqualTo(readBaseQuestion(systemDesignInterview, 3)),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(4)
        );
    }

    @Test
    void 여섯_번째_답변이면_면접이_끝나고_단계는_DEEP_DIVE로_남는다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        answerService.saveLastAnswer(draft, endEvaluation(C, verdicts(3)));

        // then
        SystemDesignAnswer lastAnswer = readAnswer(systemDesignInterview, MAX_QUESTION_COUNT);
        assertAll(
                () -> assertThat(readInterview(systemDesignInterview).getInterviewState())
                        .isEqualTo(InterviewState.FINISHED),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getStage())
                        .isEqualTo(SystemDesignStage.DEEP_DIVE),
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getCurrentDiagram())
                        .isEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(MAX_QUESTION_COUNT),
                () -> assertThat(lastAnswer.getAnswerRank()).isEqualTo(C),
                () -> assertThat(lastAnswer.getContent()).isEqualTo(ANSWER_CONTENT),
                () -> assertThat(lastAnswer.getFeedback()).isEqualTo("C 등급 피드백이에요."),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isZero()
        );
    }

    @Test
    void 끝나면_interview가_FINISHED이고_finished_at과_등급_점수_합과_종합_피드백이_저장된다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        answerService.saveLastAnswer(draft, endEvaluation(C, verdicts(3)));

        // then
        Interview interview = readInterview(systemDesignInterview);
        assertAll(
                () -> assertThat(interview.getInterviewState()).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(interview.getFinishedAt()).isNotNull(),
                // B 10 + B 10 + C 0 + A 20 + B 10 + C 0
                () -> assertThat(interview.getTotalScore()).isEqualTo(50),
                () -> assertThat(interview.getTotalFeedback()).isEqualTo(TOTAL_FEEDBACK)
        );
    }

    @Test
    void 끝나면_평가_포인트_결과와_리포트_점수가_저장된다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        Map<String, Boolean> verdicts = new LinkedHashMap<>();
        verdicts.put("READ_PATH_CACHE", true);
        verdicts.put("KEY_GENERATION_COLLISION", false);
        verdicts.put("STORAGE_ESTIMATION", true);
        verdicts.put("REDIRECT_AVAILABILITY", true);
        verdicts.put("REDIRECT_STATUS_TRADEOFF", false);

        // when
        answerService.saveLastAnswer(draft, endEvaluation(C, verdicts));

        // then
        assertAll(
                () -> assertThat(readEvaluationResults(systemDesignInterview)).containsExactly(
                        tuple("READ_PATH_CACHE", true),
                        tuple("KEY_GENERATION_COLLISION", false),
                        tuple("STORAGE_ESTIMATION", true),
                        tuple("REDIRECT_AVAILABILITY", true),
                        tuple("REDIRECT_STATUS_TRADEOFF", false)),
                // 100 × (0.5 × 3/5 + 0.5 × (0.75 + 0.75 + 0.5 + 1.0 + 0.75 + 0.5) / 6) = 65.4 → 65
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isEqualTo(65)
        );
    }

    // MET 판정은 마지막 답변 채점 클라이언트가 증거로 검증해 내린 뒤 저장한다. BaseTest의 클라이언트는 목이라, 이 면접으로 준비한
    // 채점 입력(DB에서 읽은 1~5번 답변 포함)을 SDK만 목으로 둔 실제 클라이언트에 넣는다.
    @Test
    void 끝나면_서버가_증거로_내린_판정이_평가_포인트_결과와_리포트_점수에_반영된다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        Map<String, Document> endInput = new LinkedHashMap<>();
        endInput.put("rank", Document.fromString("C"));
        endInput.put("feedback", Document.fromString("C 등급 피드백이에요."));
        endInput.put("strengths", Document.fromString("조회 경로를 캐시로 줄였어요."));
        endInput.put("improvements", Document.fromString("장애 대응을 더 구체적으로 설명해 보세요."));
        endInput.put("learning_direction", Document.fromString("장애 전환 방식을 비교해 보세요."));
        // 6번 답변 원문 인용 → MET 유지
        endInput.put("point_read_path_cache_evidence", Document.fromString("[6] \"API 서버 앞에 Redis 캐시를 두고\""));
        endInput.put("point_read_path_cache", Document.fromString("MET"));
        // 저장된 2번 답변 원문 인용 → MET 유지
        endInput.put("point_key_generation_collision_evidence", Document.fromString("[2] \"2번 답변이에요\""));
        endInput.put("point_key_generation_collision", Document.fromString("MET"));
        // 어느 답변에도 없는 인용 → NOT_MET으로 내림
        endInput.put("point_storage_estimation_evidence", Document.fromString("[3] \"보관 기간으로 저장 용량을 추정해요\""));
        endInput.put("point_storage_estimation", Document.fromString("MET"));
        // 확인되지 않은 요소 → NOT_MET으로 내림
        endInput.put("point_redirect_availability_evidence", Document.fromString("없음: 장애 전환"));
        endInput.put("point_redirect_availability", Document.fromString("MET"));
        // NOT_MET은 증거가 근거가 돼도 올리지 않음
        endInput.put("point_redirect_status_tradeoff_evidence", Document.fromString("[6] \"캐시에 없을 때만 DB를 읽어요\""));
        endInput.put("point_redirect_status_tradeoff", Document.fromString("NOT_MET"));
        SystemDesignAnswerBedrockClient endClient = realAnswerBedrockClient(endInput);

        // when
        answerService.saveLastAnswer(draft, endClient.evaluateEnd(draft.endCommand()));

        // then
        assertAll(
                () -> assertThat(readEvaluationResults(systemDesignInterview)).containsExactly(
                        tuple("READ_PATH_CACHE", true),
                        tuple("KEY_GENERATION_COLLISION", true),
                        tuple("STORAGE_ESTIMATION", false),
                        tuple("REDIRECT_AVAILABILITY", false),
                        tuple("REDIRECT_STATUS_TRADEOFF", false)),
                // LLM 판정대로면 4/5 충족으로 75점이다.
                // 100 × (0.5 × 2/5 + 0.5 × (0.75 + 0.75 + 0.5 + 1.0 + 0.75 + 0.5) / 6) = 55.4 → 55
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getReportScore()).isEqualTo(55)
        );
    }

    @Test
    void 끝나면_회원_점수에_등급_점수_합을_더한다() {
        // given
        Member member = saveMemberWithTokens(1, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, B, B, C));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        answerService.saveLastAnswer(draft, endEvaluation(D, verdicts(2)));

        // then
        // A 20 + A 20 + B 10 + B 10 + C 0 + D -10 = 50
        assertAll(
                () -> assertThat(readInterview(systemDesignInterview).getTotalScore()).isEqualTo(50),
                () -> assertThat(readMemberScore(member)).isEqualTo(150)
        );
    }

    // 등급 점수 합이 음수면 회원 점수에서 빼되 0 아래로는 내려가지 않는다. 0 하한은 점수 UPDATE의 SQL(greatest)이 정한다.
    @Test
    void 등급_점수_합이_음수여서_0_아래로_내려가면_회원_점수는_0이다() {
        // given
        Member belowZero = saveMemberWithTokens(1, 50);
        SystemDesignInterview belowZeroInterview = interviewTestSupport.saveInterviewWithAnswers(belowZero,
                List.of(F, F, F, F, F));
        SystemDesignAnswerDraft belowZeroDraft = prepare(belowZeroInterview, belowZero, MAX_QUESTION_COUNT);
        Member aboveZero = saveMemberWithTokens(1, 50);
        SystemDesignInterview aboveZeroInterview = interviewTestSupport.saveInterviewWithAnswers(aboveZero,
                List.of(D, D, D, C, C));
        SystemDesignAnswerDraft aboveZeroDraft = prepare(aboveZeroInterview, aboveZero, MAX_QUESTION_COUNT);

        // when
        answerService.saveLastAnswer(belowZeroDraft, endEvaluation(F, verdicts(0)));
        answerService.saveLastAnswer(aboveZeroDraft, endEvaluation(C, verdicts(0)));

        // then
        // F -20 × 6 = -120, D -10 × 3 + C 0 × 3 = -30
        assertAll(
                () -> assertThat(readInterview(belowZeroInterview).getTotalScore()).isEqualTo(-120),
                () -> assertThat(readMemberScore(belowZero)).isZero(),
                () -> assertThat(readInterview(aboveZeroInterview).getTotalScore()).isEqualTo(-30),
                () -> assertThat(readMemberScore(aboveZero)).isEqualTo(20)
        );
    }

    /**
     * 마지막 답변 저장이 회원 행을 엔티티로 고치면, 저장하는 사이 커밋된 프로필 수정(닉네임, 프로필 완료)을 저장의 커밋이 처음 읽은 값으로
     * 되돌린다. 점수만 바꾸는 UPDATE는 다른 컬럼을 쓰지 않는다. 저장을 토큰 차감 직전에 세우고, 프로필 수정이 끝났거나 회원 행 잠금을
     * 기다리기 시작하면 푼다.
     */
    @Test
    void 마지막_답변을_저장하는_사이_프로필을_바꿔도_바꾼_닉네임과_프로필_완료가_남는다() throws Exception {
        // given
        Member member = saveMemberWithTokens(1, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        raceTestSupport.runWhileTokenChargePaused(member.getId(),
                () -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))),
                () -> memberService.updateProfile(new MemberAuth(member.getId()),
                        new ProfileUpdateRequest(CHANGED_NICKNAME)),
                MEMBER_TABLE);

        // then
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        assertAll(
                () -> assertThat(reloaded.getNickname()).isEqualTo(CHANGED_NICKNAME),
                () -> assertThat(reloaded.getProfileCompleted()).isTrue(),
                () -> assertThat(reloaded.getScore()).isEqualTo(220)
        );
    }

    /**
     * 반대 방향. 프로필 수정이 회원을 읽은 뒤 마지막 답변 저장이 점수를 더해 커밋하고, 그다음 프로필 수정이 커밋한다. 프로필 수정의 UPDATE가
     * 모든 컬럼을 쓰면 읽어 둔 옛 점수로 더한 점수를 지운다. 바꾼 컬럼(닉네임, 프로필 완료)만 써야 점수가 남는다.
     */
    @Test
    void 프로필_수정이_회원을_읽은_뒤_면접이_끝나도_더한_점수가_남는다() throws Exception {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        CountDownLatch profileRead = new CountDownLatch(1);
        CountDownLatch lastAnswerSaved = new CountDownLatch(1);
        ExecutorService profileUpdater = Executors.newSingleThreadExecutor();
        try {
            Future<?> profileUpdate = profileUpdater.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                memberService.updateProfile(new MemberAuth(member.getId()), new ProfileUpdateRequest(CHANGED_NICKNAME));
                profileRead.countDown();
                awaitLatch(lastAnswerSaved);
            }));
            assertThat(profileRead.await(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

            // when
            answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5)));
            lastAnswerSaved.countDown();

            // then
            assertThat(profileUpdate).succeedsWithin(CONCURRENT_TASK_TIMEOUT);
        } finally {
            // 단언이 중간에 실패해도 멈춰 둔 프로필 수정을 풀고 끝나기를 기다려, 다음 테스트에 쓰기가 남지 않게 한다.
            lastAnswerSaved.countDown();
            profileUpdater.shutdown();
            if (!profileUpdater.awaitTermination(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                profileUpdater.shutdownNow();
            }
        }
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        // A 20 × 6 = 120
        assertAll(
                () -> assertThat(reloaded.getScore()).isEqualTo(120),
                () -> assertThat(reloaded.getNickname()).isEqualTo(CHANGED_NICKNAME),
                () -> assertThat(reloaded.getProfileCompleted()).isTrue()
        );
    }

    @Test
    void 끝난_면접은_요구사항_단계보다_먼저_끝남으로_거절한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview finishedInterview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .build());
        SystemDesignInterview finishedInRequirements = systemDesignInterviewRepository.save(
                SystemDesignInterviewFixtureBuilder.builder()
                        .interview(finishedInterview)
                        .problem(problemTestSupport.saveProblem())
                        .stage(SystemDesignStage.REQUIREMENTS)
                        .build());
        SystemDesignInterview finishedInDeepDive = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A, A));

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> precheck(finishedInRequirements, member, 1))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(INTERVIEW_FINISHED_MESSAGE),
                () -> assertThatThrownBy(() -> precheck(finishedInDeepDive, member, MAX_QUESTION_COUNT))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(INTERVIEW_FINISHED_MESSAGE),
                () -> assertThatThrownBy(() -> precheck(finishedInDeepDive, member, null))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(INTERVIEW_FINISHED_MESSAGE)
        );
    }

    @Test
    void 요구사항_단계에서는_요구사항_정리를_먼저_끝내라고_409다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member).build());
        SystemDesignInterview requirementsStage = systemDesignInterviewRepository.save(
                SystemDesignInterviewFixtureBuilder.builder()
                        .interview(interview)
                        .problem(problemTestSupport.saveProblem())
                        .stage(SystemDesignStage.REQUIREMENTS)
                        .build());

        // when & then
        assertThatThrownBy(() -> precheck(requirementsStage, member, 1))
                .isInstanceOf(ConflictException.class)
                .hasMessage("요구사항 정리를 먼저 끝내 주세요.");
    }

    @Test
    void 질문_순번이_null이거나_다르면_409다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> precheck(systemDesignInterview, member, null))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(NOT_CURRENT_QUESTION_MESSAGE),
                () -> assertThatThrownBy(() -> precheck(systemDesignInterview, member, 1))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(NOT_CURRENT_QUESTION_MESSAGE),
                () -> assertThatThrownBy(() -> precheck(systemDesignInterview, member, 3))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(NOT_CURRENT_QUESTION_MESSAGE),
                // 질문 PK(순번 + 2)로는 답할 수 없다.
                () -> assertThatThrownBy(() -> precheck(systemDesignInterview, member,
                        Math.toIntExact(readQuestion(systemDesignInterview, 2).getId())))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage(NOT_CURRENT_QUESTION_MESSAGE),
                () -> assertThat(precheck(systemDesignInterview, member, 2)).isEqualTo(2)
        );
    }

    // 락 안에서 준비한 뒤 LLM을 부르는 동안 다른 요청이 같은 질문의 답을 저장한 경우(락 TTL이 지난 경우 등)다.
    @Test
    void 저장_직전에_이미_답이_있으면_실패한다() {
        // given
        Member member = saveMemberWithTokens(6);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 1);
        answerRepository.save(SystemDesignAnswerFixtureBuilder.builder()
                .question(readQuestion(systemDesignInterview, 1))
                .content("먼저 저장된 답변이에요.")
                .build());

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft, answerEvaluation(A, "다듬은 2번 질문이에요.")))
                .isInstanceOf(ConflictException.class)
                .hasMessage(NOT_CURRENT_QUESTION_MESSAGE);
        assertAll(
                () -> assertThat(readAnswers(systemDesignInterview))
                        .extracting(SystemDesignAnswer::getContent)
                        .containsExactly("먼저 저장된 답변이에요."),
                () -> assertThat(readQuestions(systemDesignInterview)).hasSize(1),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(6)
        );
    }

    @Test
    void 저장_직전에_면접이_끝났으면_마지막_답변을_저장하지_않는다() {
        // given
        Member member = saveMemberWithTokens(6, 100);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(A, A, A, A, A));
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);
        answerRepository.save(SystemDesignAnswerFixtureBuilder.builder()
                .question(readQuestion(systemDesignInterview, MAX_QUESTION_COUNT))
                .content("먼저 저장된 마지막 답변이에요.")
                .build());
        Interview interview = readInterview(systemDesignInterview);
        interview.evaluate("먼저 저장된 종합 피드백이에요.", 100);
        interviewRepository.save(interview);

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft, endEvaluation(A, verdicts(5))))
                .isInstanceOf(ConflictException.class)
                .hasMessage(INTERVIEW_FINISHED_MESSAGE);
        assertAll(
                () -> assertThat(readAnswers(systemDesignInterview)).hasSize(MAX_QUESTION_COUNT),
                () -> assertThat(readEvaluationResults(systemDesignInterview)).isEmpty(),
                () -> assertThat(readInterview(systemDesignInterview).getTotalFeedback())
                        .isEqualTo("먼저 저장된 종합 피드백이에요."),
                () -> assertThat(readMemberScore(member)).isEqualTo(100),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(6)
        );
    }

    @Test
    void 채점_입력에는_역질문과_이전_대화와_이번_답변과_다음_기준_질문이_들어간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A));
        saveRequirementQuestion(systemDesignInterview, 1, "하루에 몇 개나 만들어지나요?", List.of("DAILY_CREATION_VOLUME"));
        saveRequirementQuestion(systemDesignInterview, 2, "통계도 필요한가요?", List.of("CLICK_STATISTICS"));

        // when
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, 3);

        // then
        SystemDesignAnswerCommand command = draft.answerCommand();
        assertAll(
                () -> assertThat(draft.isLast()).isFalse(),
                () -> assertThat(draft.endCommand()).isNull(),
                () -> assertThat(draft.interviewId()).isEqualTo(systemDesignInterview.getInterview().getId()),
                () -> assertThat(draft.memberId()).isEqualTo(member.getId()),
                () -> assertThat(draft.questionOrder()).isEqualTo(3),
                () -> assertThat(draft.content()).isEqualTo(ANSWER_CONTENT),
                () -> assertThat(draft.diagram()).isEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(command.interviewId()).isEqualTo(systemDesignInterview.getInterview().getId()),
                () -> assertThat(command.problem().title()).isEqualTo(SystemDesignProblemTestSupport.TITLE),
                () -> assertThat(command.problem().requirements())
                        .isEqualTo(SystemDesignProblemContextFixture.URL_SHORTENER_REQUIREMENTS),
                () -> assertThat(command.problem().evaluationPoints())
                        .isEqualTo(SystemDesignProblemContextFixture.URL_SHORTENER_EVALUATION_POINTS),
                () -> assertThat(command.requirementTurns()).containsExactly(
                        new SystemDesignRequirementTurn("하루에 몇 개나 만들어지나요?", "1번 역질문의 답이에요."),
                        new SystemDesignRequirementTurn("통계도 필요한가요?", "2번 역질문의 답이에요.")),
                () -> assertThat(command.confirmedRequirements()).containsExactly(
                        new SystemDesignConfirmedRequirement("하루 생성량", DAILY_FACT, SEED),
                        new SystemDesignConfirmedRequirement("클릭 통계", CLICK_FACT, SEED)),
                () -> assertThat(command.previousTurns()).containsExactly(
                        new SystemDesignAnswerTurn(1, SystemDesignStage.HIGH_LEVEL,
                                readBaseQuestion(systemDesignInterview, 1), "1번 답변이에요."),
                        new SystemDesignAnswerTurn(2, SystemDesignStage.HIGH_LEVEL, "다듬은 2번 질문이에요.",
                                "2번 답변이에요.")),
                () -> assertThat(command.currentTurn()).isEqualTo(new SystemDesignAnswerTurn(3,
                        SystemDesignStage.HIGH_LEVEL, "다듬은 3번 질문이에요.", ANSWER_CONTENT)),
                () -> assertThat(command.currentDiagram()).isEqualTo(SUBMITTED_DIAGRAM),
                () -> assertThat(command.nextBaseQuestion()).isEqualTo(new SystemDesignNextBaseQuestion(4,
                        SystemDesignStage.DEEP_DIVE, readBaseQuestion(systemDesignInterview, 4)))
        );
    }

    @Test
    void 마지막_질문의_채점_입력에는_확인한_요구사항_code가_중복_없이_들어간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A, C, B, D));
        saveRequirementQuestion(systemDesignInterview, 1, "하루에 몇 개나 만들어지나요?", List.of("DAILY_CREATION_VOLUME"));
        saveRequirementQuestion(systemDesignInterview, 2, "조회는 얼마나 되고 하루 몇 개인가요?",
                List.of("DAILY_CREATION_VOLUME", "READ_WRITE_RATIO"));
        saveRequirementQuestion(systemDesignInterview, 3, "인증은 필요한가요?", List.of());

        // when
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // then
        SystemDesignEndCommand command = draft.endCommand();
        assertAll(
                () -> assertThat(draft.isLast()).isTrue(),
                () -> assertThat(draft.answerCommand()).isNull(),
                () -> assertThat(command.confirmedRequirementCodes())
                        .containsExactly("DAILY_CREATION_VOLUME", "READ_WRITE_RATIO"),
                () -> assertThat(command.confirmedRequirements()).containsExactly(
                        new SystemDesignConfirmedRequirement("하루 생성량", DAILY_FACT, SEED),
                        new SystemDesignConfirmedRequirement("조회와 생성 비율", RATIO_FACT, SEED)),
                () -> assertThat(command.requirementTurns()).hasSize(3),
                () -> assertThat(command.previousTurns())
                        .extracting(SystemDesignAnswerTurn::questionOrder, SystemDesignAnswerTurn::stage)
                        .containsExactly(
                                tuple(1, SystemDesignStage.HIGH_LEVEL),
                                tuple(2, SystemDesignStage.HIGH_LEVEL),
                                tuple(3, SystemDesignStage.HIGH_LEVEL),
                                tuple(4, SystemDesignStage.DEEP_DIVE),
                                tuple(5, SystemDesignStage.DEEP_DIVE)),
                () -> assertThat(command.currentTurn()).isEqualTo(new SystemDesignAnswerTurn(MAX_QUESTION_COUNT,
                        SystemDesignStage.DEEP_DIVE, "다듬은 6번 질문이에요.", ANSWER_CONTENT)),
                () -> assertThat(command.currentDiagram()).isEqualTo(SUBMITTED_DIAGRAM)
        );
    }

    // 리포트에 보이는 것과 채점이 보는 것이 같아야 한다. 마지막 답변 채점 입력의 확정한 요구사항과, 그 답변을 저장해 면접을 끝낸 뒤
    // 조회한 리포트의 confirmed_requirements가 같은 목록이다(배포 전 행, 모델이 적은 시드 항목, 묻지 않은 시드의 항목이 섞인 기록).
    @Test
    void 마지막_답변_채점_입력의_확정한_요구사항은_면접을_끝낸_뒤_리포트와_같다() {
        // given
        Member member = saveMemberWithTokens(1);
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, B, C, A, B));
        saveRequirementQuestion(systemDesignInterview, 1, "얼마나 오래 보관하나요?", List.of("RETENTION_PERIOD"),
                SystemDesignRequirementAnswerType.SEED);
        saveRequirementQuestion(systemDesignInterview, 2, "하루 생성량과 커스텀 별칭 지원 여부를 알려 주세요.",
                List.of("DAILY_CREATION_VOLUME"), SystemDesignRequirementAnswerType.MIXED,
                item("하루 생성량", "하루 평균 10만 개가 만들어진다.", SEED),
                item("클릭 통계", "통계 기능은 이번 범위에서 뺀다.", SEED),
                item("커스텀 별칭", "커스텀 별칭은 이번 범위에서 뺀다.", ASSUMED));
        saveRequirementQuestion(systemDesignInterview, 3, "어떤 DB를 써야 하나요?", List.of(),
                SystemDesignRequirementAnswerType.DECLINED);
        jdbcTemplate.update("UPDATE system_design_requirement_question "
                + "SET answer_type = NULL, requirement_items = NULL "
                + "WHERE system_design_interview_id = ? AND question_order = 1", systemDesignInterview.getId());
        SystemDesignAnswerDraft draft = prepare(systemDesignInterview, member, MAX_QUESTION_COUNT);

        // when
        answerService.saveLastAnswer(draft, endEvaluation(C, verdicts(3)));
        SystemDesignReportResponse report = reportService.findReport(systemDesignInterview.getInterview().getId(),
                member.getId());

        // then
        assertAll(
                () -> assertThat(draft.endCommand().confirmedRequirements()).containsExactly(
                        new SystemDesignConfirmedRequirement("보관 기간", RETENTION_FACT, SEED),
                        new SystemDesignConfirmedRequirement("하루 생성량", "하루 평균 10만 개가 만들어진다.", SEED),
                        new SystemDesignConfirmedRequirement("커스텀 별칭", "커스텀 별칭은 이번 범위에서 뺀다.", ASSUMED)),
                () -> assertThat(report.confirmedRequirements()).containsExactly(
                        new SystemDesignConfirmedRequirementResponse("보관 기간", RETENTION_FACT, SEED),
                        new SystemDesignConfirmedRequirementResponse("하루 생성량", "하루 평균 10만 개가 만들어진다.", SEED),
                        new SystemDesignConfirmedRequirementResponse("커스텀 별칭", "커스텀 별칭은 이번 범위에서 뺀다.", ASSUMED))
        );
    }

    // 채점 user 메시지에는 면접자가 역질문으로 들은 것만 들어간다. 묻지 않은 숨은 요구사항을 모델이 확정 항목에 적었어도(시드 이름의
    // SEED·ASSUMED 항목) 그 이름과 정해 둔 사실은 답변 평가(L2) 메시지에 없다. 마지막 답변 평가(L3)는 확인 여부 줄에 이름만 있고
    // 정해 둔 사실은 없다.
    @Test
    void 채점_user_메시지에는_묻지_않은_숨은_요구사항의_사실이_없다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview designing = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B, A));
        SystemDesignInterview lastQuestion = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A, C, B, D));
        for (SystemDesignInterview systemDesignInterview : List.of(designing, lastQuestion)) {
            saveRequirementQuestion(systemDesignInterview, 1, "하루에 몇 개나 만들어지나요?", List.of("DAILY_CREATION_VOLUME"),
                    SystemDesignRequirementAnswerType.SEED,
                    item("하루 생성량", "하루 평균 10만 개가 만들어진다.", SEED),
                    item("클릭 통계", CLICK_FACT, SEED));
            saveRequirementQuestion(systemDesignInterview, 2, "커스텀 별칭도 지원하나요?", List.of(),
                    SystemDesignRequirementAnswerType.ASSUMED,
                    item("보관 기간", RETENTION_FACT, ASSUMED),
                    item("커스텀 별칭", "커스텀 별칭은 이번 범위에서 뺀다.", ASSUMED));
        }

        // when
        String answerMessage = SystemDesignUserMessages.answer(prepare(designing, member, 3).answerCommand());
        String endMessage = SystemDesignUserMessages.end(prepare(lastQuestion, member, MAX_QUESTION_COUNT)
                .endCommand());

        // then
        List<Requirement> unasked = SystemDesignProblemContextFixture.URL_SHORTENER_REQUIREMENTS.stream()
                .filter(requirement -> !requirement.code().equals("DAILY_CREATION_VOLUME"))
                .toList();
        String[] unaskedFacts = unasked.stream().map(Requirement::answer).toArray(String[]::new);
        String[] unaskedNames = unasked.stream().map(Requirement::name).toArray(String[]::new);
        String confirmedLines = """
                - SEED | 이름: 하루 생성량 | 내용: 하루 평균 10만 개가 만들어진다.
                - ASSUMED | 이름: 커스텀 별칭 | 내용: 커스텀 별칭은 이번 범위에서 뺀다.
                </confirmed_requirements>""";
        assertAll(
                () -> assertThat(answerMessage).contains(confirmedLines),
                () -> assertThat(endMessage).contains(confirmedLines),
                () -> assertThat(answerMessage).doesNotContain(unaskedFacts).doesNotContain(unaskedNames),
                () -> assertThat(endMessage).doesNotContain(unaskedFacts)
        );
    }

    @Test
    void 답변이_있으면_Redis_값과_상관없이_COMPLETED다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = systemDesignInterview.getInterview().getId();
        stateStore.markFailed(interviewId, 1);

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(), 1);

        // then
        assertThat(response).isEqualTo(new SystemDesignAnswerCompletedResponse(InterviewProceedState.COMPLETED,
                InterviewState.IN_PROGRESS, SystemDesignStage.HIGH_LEVEL, B, 2, "다듬은 2번 질문이에요."));
    }

    @Test
    void 답변이_없고_LLM_PENDING이면_LLM_PENDING이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());
        Long interviewId = systemDesignInterview.getInterview().getId();
        stateStore.markPending(interviewId, 1);

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(), 1);

        // then
        assertThat(response).isEqualTo(new SystemDesignAnswerPendingResponse(InterviewProceedState.LLM_PENDING));
    }

    @Test
    void 답변이_없고_상태가_없으면_LLM_FAILED다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when
        SystemDesignAnswerResultResponse withoutState = answerService.findAnswerResult(interviewId, member.getId(), 1);
        stateStore.markFailed(interviewId, 1);
        SystemDesignAnswerResultResponse failed = answerService.findAnswerResult(interviewId, member.getId(), 1);

        // then
        assertAll(
                () -> assertThat(withoutState)
                        .isEqualTo(new SystemDesignAnswerPendingResponse(InterviewProceedState.LLM_FAILED)),
                () -> assertThat(failed)
                        .isEqualTo(new SystemDesignAnswerPendingResponse(InterviewProceedState.LLM_FAILED))
        );
    }

    // 워커는 저장을 커밋한 뒤 COMPLETED를 쓴다. 폴링이 답변을 읽은 뒤 Redis를 읽기 전에 워커가 끝나면 이 상태를 본다.
    // 실패로 보내면 저장된 답변을 다시 내게 되므로, 채점 중으로 보내 다음 폴링이 저장된 답변을 읽게 한다.
    @Test
    void 답변이_없는데_Redis가_COMPLETED면_LLM_PENDING이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of());
        Long interviewId = systemDesignInterview.getInterview().getId();
        stateStore.markCompleted(interviewId, 1);

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(), 1);

        // then
        assertThat(response).isEqualTo(new SystemDesignAnswerPendingResponse(InterviewProceedState.LLM_PENDING));
    }

    @Test
    void 지난_질문을_조회하면_그_답변을_처리한_결과를_준다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A, C));
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(), 1);

        // then
        // 면접의 지금 단계(DEEP_DIVE)가 아니라 그 답변 다음 질문(2번)의 단계다.
        assertAll(
                () -> assertThat(readSystemDesignInterview(systemDesignInterview).getStage())
                        .isEqualTo(SystemDesignStage.DEEP_DIVE),
                () -> assertThat(response).isEqualTo(new SystemDesignAnswerCompletedResponse(
                        InterviewProceedState.COMPLETED, InterviewState.IN_PROGRESS, SystemDesignStage.HIGH_LEVEL, B,
                        2, "다듬은 2번 질문이에요."))
        );
    }

    @Test
    void 세_번째_답변의_결과는_DEEP_DIVE와_4번_질문이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A, C));
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(), 3);

        // then
        assertThat(response).isEqualTo(new SystemDesignAnswerCompletedResponse(InterviewProceedState.COMPLETED,
                InterviewState.IN_PROGRESS, SystemDesignStage.DEEP_DIVE, C, 4, "다듬은 4번 질문이에요."));
    }

    @Test
    void 마지막_답변의_결과는_FINISHED이고_다음_질문이_null이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member,
                List.of(B, A, C, B, D, F));
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when
        SystemDesignAnswerResultResponse response = answerService.findAnswerResult(interviewId, member.getId(),
                MAX_QUESTION_COUNT);

        // then
        assertThat(response).isEqualTo(new SystemDesignAnswerCompletedResponse(InterviewProceedState.COMPLETED,
                InterviewState.FINISHED, SystemDesignStage.DEEP_DIVE, F, null, null));
    }

    @Test
    void 아직_없는_질문은_404다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId, member.getId(), 3))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE),
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId, member.getId(), 0))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE),
                // 질문 2번의 PK는 4다. PK로 찾으면 다른 질문이 나온다.
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId, member.getId(),
                        Math.toIntExact(readQuestion(systemDesignInterview, 2).getId())))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE)
        );
    }

    // 숫자로 바꾸지 못한 질문 순번(null)은 경로 값 오류라 소유자 검사보다 먼저 없는 질문으로 알린다.
    @Test
    void 질문_순번이_null이면_소유자_검사보다_먼저_404다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("다른 회원").build());
        SystemDesignInterview systemDesignInterview = interviewTestSupport.saveInterviewWithAnswers(member, List.of(B));
        Long interviewId = systemDesignInterview.getInterview().getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId, member.getId(), null))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE),
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId, otherMember.getId(), null))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE),
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(interviewId + 999L, member.getId(), null))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage(QUESTION_NOT_FOUND_MESSAGE)
        );
    }

    private int precheck(SystemDesignInterview systemDesignInterview, Member member, Integer questionOrder) {
        return answerService.precheck(systemDesignInterview.getInterview().getId(), member.getId(), questionOrder);
    }

    private SystemDesignAnswerDraft prepare(SystemDesignInterview systemDesignInterview, Member member,
                                            int questionOrder) {
        return answerService.prepare(systemDesignInterview.getInterview().getId(), member.getId(), questionOrder,
                ANSWER_CONTENT, SUBMITTED_DIAGRAM);
    }

    private static SystemDesignAnswerEvaluation answerEvaluation(AnswerRank rank, String nextQuestion) {
        return new SystemDesignAnswerEvaluation(rank, rank + " 등급 피드백이에요.", nextQuestion);
    }

    // SDK 클라이언트만 목으로 두고 마지막 답변 평가 도구 호출 하나를 돌려주는 실제 채점 클라이언트
    private SystemDesignAnswerBedrockClient realAnswerBedrockClient(Map<String, Document> endInput) {
        BedrockRuntimeClient bedrockRuntimeClient = mock(BedrockRuntimeClient.class);
        given(bedrockRuntimeClient.converse(any(ConverseRequest.class))).willReturn(ConverseResponse.builder()
                .stopReason(StopReason.TOOL_USE)
                .output(ConverseOutput.builder()
                        .message(Message.builder()
                                .role(ConversationRole.ASSISTANT)
                                .content(ContentBlock.fromToolUse(ToolUseBlock.builder()
                                        .toolUseId("tool-use-1")
                                        .name("submit_system_design_end")
                                        .input(Document.fromMap(endInput))
                                        .build()))
                                .build())
                        .build())
                .build());
        BedrockConverseProperties properties = BedrockConversePropertiesFixture.create();
        return new SystemDesignAnswerBedrockClient(
                new BedrockConverseClient(bedrockRuntimeClient, properties, objectMapper), properties);
    }

    private static SystemDesignEndEvaluation endEvaluation(AnswerRank rank, Map<String, Boolean> metByPointCode) {
        return new SystemDesignEndEvaluation(rank, rank + " 등급 피드백이에요.", TOTAL_FEEDBACK, metByPointCode);
    }

    // URL 단축기 문제의 평가 포인트 5개 중 앞에서부터 metCount개를 충족한 판정
    private static Map<String, Boolean> verdicts(int metCount) {
        List<EvaluationPoint> points = SystemDesignProblemContextFixture.URL_SHORTENER_EVALUATION_POINTS;
        Map<String, Boolean> metByPointCode = new LinkedHashMap<>();
        for (int index = 0; index < points.size(); index++) {
            metByPointCode.put(points.get(index).code(), index < metCount);
        }
        return metByPointCode;
    }

    private void saveRequirementQuestion(SystemDesignInterview systemDesignInterview, int questionOrder,
                                         String content, List<String> askedRequirementCodes) {
        saveRequirementQuestion(systemDesignInterview, questionOrder, content, askedRequirementCodes,
                SystemDesignRequirementAnswerType.SEED);
    }

    private void saveRequirementQuestion(SystemDesignInterview systemDesignInterview, int questionOrder,
                                         String content, List<String> askedRequirementCodes,
                                         SystemDesignRequirementAnswerType answerType,
                                         SystemDesignRequirementItem... items) {
        requirementQuestionRepository.save(SystemDesignRequirementQuestionFixtureBuilder.builder()
                .systemDesignInterview(systemDesignInterview)
                .questionOrder(questionOrder)
                .content(content)
                .answer(questionOrder + "번 역질문의 답이에요.")
                .askedRequirementCodes(askedRequirementCodes)
                .answerType(answerType)
                .requirementItems(List.of(items))
                .build());
    }

    private static SystemDesignRequirementItem item(String name, String detail, SystemDesignRequirementSource source) {
        return new SystemDesignRequirementItem(name, detail, source);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("기다리던 신호가 오지 않았습니다.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        return saveMemberWithTokens(freeTokenCount, 0);
    }

    private Member saveMemberWithTokens(int freeTokenCount, int score) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().score(score).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private String readBaseQuestion(SystemDesignInterview systemDesignInterview, int questionOrder) {
        return problemQuestionRepository.findByProblemAndQuestionOrder(systemDesignInterview.getProblem(),
                questionOrder).orElseThrow().getContent();
    }

    private List<SystemDesignQuestion> readQuestions(SystemDesignInterview systemDesignInterview) {
        return questionRepository.findBySystemDesignInterviewOrderByQuestionOrderAsc(systemDesignInterview);
    }

    private SystemDesignQuestion readQuestion(SystemDesignInterview systemDesignInterview, int questionOrder) {
        return questionRepository.findBySystemDesignInterviewAndQuestionOrder(systemDesignInterview, questionOrder)
                .orElseThrow();
    }

    private List<SystemDesignAnswer> readAnswers(SystemDesignInterview systemDesignInterview) {
        return answerRepository.findByQuestionIn(readQuestions(systemDesignInterview));
    }

    private SystemDesignAnswer readAnswer(SystemDesignInterview systemDesignInterview, int questionOrder) {
        return answerRepository.findByQuestion(readQuestion(systemDesignInterview, questionOrder)).orElseThrow();
    }

    private SystemDesignInterview readSystemDesignInterview(SystemDesignInterview systemDesignInterview) {
        return systemDesignInterviewRepository.findById(systemDesignInterview.getId()).orElseThrow();
    }

    private Interview readInterview(SystemDesignInterview systemDesignInterview) {
        return interviewRepository.findById(systemDesignInterview.getInterview().getId()).orElseThrow();
    }

    // 평가 포인트 code는 지연 로딩이라 트랜잭션 안에서 읽는다. 저장한 순서(문제의 평가 포인트 순서)대로 준다.
    private List<Tuple> readEvaluationResults(SystemDesignInterview systemDesignInterview) {
        return transactionTemplate.execute(status -> evaluationResultRepository
                .findBySystemDesignInterview(systemDesignInterview).stream()
                .sorted(Comparator.comparing(SystemDesignEvaluationResult::getId))
                .map(result -> tuple(result.getEvaluationPoint().getCode(), result.isMet()))
                .toList());
    }

    private int readTokenCount(Member member, TokenType type) {
        return tokenRepository.findByMemberIdAndType(member.getId(), type).orElseThrow().getTokenCount();
    }

    private int readMemberScore(Member member) {
        return memberRepository.findById(member.getId()).orElseThrow().getScore();
    }

    private TokenPurchaseRequest createTokenPurchaseRequest() {
        return new TokenPurchaseRequest("payment_key", "order_id", TokenProduct.TOKEN_10.getPrice(),
                TokenProduct.TOKEN_10.getOrderName(), TokenProduct.TOKEN_10.name());
    }

    private TosspaymentsPaymentResponse createConfirmedTokenPaymentResponse() {
        return new TosspaymentsPaymentResponse(
                "payment_key", PaymentType.NORMAL, "order_id", TokenProduct.TOKEN_10.getOrderName(),
                "tvivarepublica", "KRW", "카드", TokenProduct.TOKEN_10.getPrice(), TokenProduct.TOKEN_10.getPrice(),
                TosspaymentsStatus.DONE, LocalDateTime.now(), LocalDateTime.now(),
                "transaction_key", 9091L, 909L, 0L, 0L, true,
                "{}", null, null, null, "KR", null, null
        );
    }
}
