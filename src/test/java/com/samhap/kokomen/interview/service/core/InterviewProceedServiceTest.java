package com.samhap.kokomen.interview.service.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.answer.repository.AnswerRepository;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.fixture.answer.AnswerFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.interview.BedrockResponseFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.QuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.RootQuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenPurchaseFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.Question;
import com.samhap.kokomen.interview.domain.RootQuestion;
import com.samhap.kokomen.interview.external.dto.response.BedrockConverseResponse;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.QuestionRepository;
import com.samhap.kokomen.interview.repository.RootQuestionRepository;
import com.samhap.kokomen.interview.tool.InterviewProceedResult;
import com.samhap.kokomen.interview.tool.QuestionAndAnswers;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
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
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 답변 토큰 차감은 진행 결과 저장과 같은 트랜잭션이다. 그래서 응답 해석이나 저장, 커밋이 실패한 진행에는 토큰이 그대로 남아 있어야 한다.
 * 저장 메서드는 트랜잭션보다 먼저 이 회원의 토큰 락을 잡는다.
 */
class InterviewProceedServiceTest extends BaseTest {

    private static final int INITIAL_FREE_TOKEN_COUNT = 20;
    private static final int TOTAL_FEEDBACK_MAX_LENGTH = 2_000;
    // 회원 단위 토큰 락(@DistributedLock(prefix = "token"))의 Redisson 락 이름. 저장 메서드와 토큰 구매·환불이 같은 락을 잡는다.
    private static final String TOKEN_LOCK_KEY_PREFIX = "lock:token:";
    private static final Duration CONCURRENT_TASK_TIMEOUT = Duration.ofSeconds(10);
    private static final String CHANGED_NICKNAME = "바꾼 닉네임";
    private static final String MEMBER_TABLE = "member";
    private static final String INTERVIEW_TABLE = "interview";

    @Autowired
    private InterviewProceedService interviewProceedService;
    @Autowired
    private TokenFacadeService tokenFacadeService;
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
    private TokenPurchaseRepository tokenPurchaseRepository;
    @Autowired
    private MemberService memberService;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;
    @Autowired
    private MySqlPerformanceSchemaProbe performanceSchemaProbe;

    @Test
    void 면접을_이어가면_다음_질문과_답변을_저장하고_답변_토큰_1개를_차감한다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, 1);
        BedrockConverseResponse response = BedrockResponseFixtureBuilder.builder()
                .nextQuestion("데드락이 발생하는 조건은 무엇인가요?")
                .buildProceed();

        // when
        InterviewProceedResult result = interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(
                member.getId(), createQuestionAndAnswers(interview, curQuestion), response, interview.getId());

        // then
        assertThat(result.isInProgress()).isTrue();
        assertThat(result.getNextQuestion().getContent()).isEqualTo("데드락이 발생하는 조건은 무엇인가요?");
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent();
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT - 1);
    }

    @Test
    void 마지막_답변이면_면접을_끝내고_답변_토큰_1개를_차감한다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);

        // when
        InterviewProceedResult result = interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(
                member.getId(), createQuestionAndAnswers(interview, curQuestion),
                BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId());

        // then
        assertThat(result.isInProgress()).isFalse();
        assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.FINISHED);
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT - 1);
    }

    @Test
    void 마지막_답변이면_면접_총점을_회원_점수에_더한다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);

        // when
        interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                createQuestionAndAnswers(interview, curQuestion), BedrockResponseFixtureBuilder.builder().buildEnd(),
                interview.getId());

        // then
        Integer totalScore = readInterview(interview).getTotalScore();
        assertThat(totalScore).isPositive();
        assertThat(readMemberScore(member)).isEqualTo(totalScore);
    }

    /**
     * 차감은 면접 평가 UPDATE를 flush한 뒤 별도 트랜잭션에서 실행되므로, 그동안 진행 트랜잭션이 면접·답변 행 락을 쥐고 있다.
     * 유료 토큰 차감은 token과 token_purchase를 함께 갱신하는데, 이 락에 막히지 않고 끝나야 한다.
     */
    @Test
    void 마지막_답변을_유료_토큰으로_차감해도_면접을_끝낸다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(0).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(1).build());
        TokenPurchase tokenPurchase = tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                .memberId(member.getId()).purchaseCount(1).state(TokenPurchaseState.USABLE).build());
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);

        // when
        InterviewProceedResult result = interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(
                member.getId(), createQuestionAndAnswers(interview, curQuestion),
                BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId());

        // then
        assertThat(result.isInProgress()).isFalse();
        assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.FINISHED);
        assertThat(tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow()
                .getTokenCount()).isZero();
        assertThat(tokenPurchaseRepository.findById(tokenPurchase.getId()).orElseThrow().getRemainingCount())
                .isZero();
    }

    /**
     * 토큰 구매는 토큰 락을 쥔 채 결제 승인을 기다리고, 승인 뒤 token_purchase INSERT의 FK 검사로 회원 행 S 락을 잡는다. 저장은 트랜잭션을
     * 시작하기 전에 토큰 락을 잡으므로, 구매가 락을 쥔 동안 DB 잠금을 하나도 쥐지 않고 기다린다(면접 행도 아직 잠그지 않았다). 그래서 구매가
     * 회원 행을 기다릴 일이 없고, 구매가 커밋해 락을 풀면 저장이 이어받는다. 저장이 행 잠금을 쥔 채 토큰 락을 기다리면 DB가 모르는 순환이
     * 생겨 토큰 락 대기 시간(3초)이 지나야 풀리고, 그때 답변이 실패해 면접이 끝나지 않는다.
     */
    @Test
    void 토큰_구매_승인_중에_마지막_답변을_차감해도_면접을_끝낸다() throws InterruptedException {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);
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
            Future<InterviewProceedResult> proceed = executorService.submit(
                    () -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                            questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()));
            // 저장이 토큰 락을 요청한 뒤에 그때 쥔 면접 행 잠금을 세고 결제 승인을 끝낸다.
            verify(redissonClient, timeout(CONCURRENT_TASK_TIMEOUT.toMillis()))
                    .getLock(TOKEN_LOCK_KEY_PREFIX + member.getId());
            long interviewLocksWhileWaiting = performanceSchemaProbe.countLocks(INTERVIEW_TABLE,
                    String.valueOf(interview.getId()));
            confirmReleased.countDown();

            // then
            assertThat(purchase).succeedsWithin(CONCURRENT_TASK_TIMEOUT);
            assertThat(proceed).succeedsWithin(CONCURRENT_TASK_TIMEOUT)
                    .extracting(InterviewProceedResult::isInProgress)
                    .isEqualTo(false);
            assertThat(interviewLocksWhileWaiting).isZero();
        } finally {
            // 단언이 중간에 실패해도 멈춰 둔 결제 승인을 풀고 두 작업이 끝나기를 기다려, 다음 테스트에 쓰기가 남지 않게 한다.
            confirmReleased.countDown();
            executorService.shutdown();
            if (!executorService.awaitTermination(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                executorService.shutdownNow();
            }
        }
        Interview finishedInterview = readInterview(interview);
        assertThat(finishedInterview.getInterviewState()).isEqualTo(InterviewState.FINISHED);
        assertThat(readMemberScore(member)).isEqualTo(finishedInterview.getTotalScore());
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT - 1);
        assertThat(readPaidTokenCount(member)).isEqualTo(TokenProduct.TOKEN_10.getTokenCount());
    }

    /**
     * 마지막 답변 저장이 회원 행을 엔티티로 고치면, 저장하는 사이 커밋된 프로필 수정(닉네임, 프로필 완료)을 저장의 커밋이 처음 읽은 값으로
     * 되돌린다. 점수만 바꾸는 UPDATE는 다른 컬럼을 쓰지 않는다. 저장을 토큰 차감 직전에 세우고, 프로필 수정이 끝났거나 회원 행 잠금을
     * 기다리기 시작하면 푼다.
     */
    @Test
    void 마지막_답변을_저장하는_사이_프로필을_바꿔도_바꾼_닉네임과_프로필_완료가_남는다() throws Exception {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when
        raceTestSupport.runWhileTokenChargePaused(member.getId(),
                () -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                        questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()),
                () -> memberService.updateProfile(new MemberAuth(member.getId()),
                        new ProfileUpdateRequest(CHANGED_NICKNAME)),
                MEMBER_TABLE);

        // then
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        Integer totalScore = readInterview(interview).getTotalScore();
        assertAll(
                () -> assertThat(reloaded.getNickname()).isEqualTo(CHANGED_NICKNAME),
                () -> assertThat(reloaded.getProfileCompleted()).isTrue(),
                () -> assertThat(totalScore).isPositive(),
                () -> assertThat(reloaded.getScore()).isEqualTo(totalScore)
        );
    }

    // 차감과 진행 결과 저장은 한 커밋이다. 차감한 뒤 저장의 커밋이 실패하면(연결 끊김, 장애 조치 등) 진행 결과도 차감도 남지 않는다.
    @Test
    void 진행_저장이_차감_뒤_커밋에_실패하면_답변과_토큰이_그대로다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildProceed(), interview.getId()))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT),
                () -> assertThat(questionRepository.countByInterview(interview)).isEqualTo(2),
                () -> assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty()
        );
    }

    @Test
    void 마지막_답변_저장이_차감_뒤_커밋에_실패하면_면접이_끝나지_않고_토큰과_점수가_그대로다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT),
                () -> assertThat(readMemberScore(member)).isZero(),
                () -> assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty()
        );
    }

    // 커밋에 실패한 단계를 다시 저장하면(워커가 LLM_FAILED를 남기고 사용자가 다시 낸 경우) 그 단계의 토큰은 한 번만 빠진다.
    @Test
    void 커밋에_실패한_단계를_다시_저장하면_토큰을_한_번만_차감한다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, 1);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());
        QuestionAndAnswers firstSubmission = createQuestionAndAnswers(interview, curQuestion);
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                firstSubmission, BedrockResponseFixtureBuilder.builder().buildProceed(), interview.getId()))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);

        // when
        QuestionAndAnswers secondSubmission = createQuestionAndAnswers(interview, curQuestion);
        interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(), secondSubmission,
                BedrockResponseFixtureBuilder.builder().buildProceed(), interview.getId());

        // then
        assertAll(
                () -> assertThat(questionRepository.countByInterview(interview)).isEqualTo(3),
                () -> assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent(),
                () -> assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT - 1)
        );
    }

    // 잠금 순서는 결과 행(면접 행 UPDATE 포함) → 회원 행(점수 UPDATE) → 토큰 행이다. 차감 직전에 세워 보면 면접 행과 회원 행은 이미 쓰기
    // 잠금이 걸려 있어야 한다. 결과를 flush하지 않으면 JPQL 점수 UPDATE는 회원 테이블의 대기 변경만 내보내 면접 행 UPDATE가 커밋 때(토큰
    // 뒤)로 밀리고, 점수를 차감 뒤에 더하면 회원 행이 토큰 뒤로 간다.
    @Test
    void 마지막_답변_저장은_차감_직전에_면접_행과_회원_행을_이미_잠갔다() throws Exception {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when
        List<Long> lockCounts = raceTestSupport.countRowLocksAtTokenCharge(member.getId(),
                () -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                        questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()),
                INTERVIEW_TABLE, String.valueOf(interview.getId()), MEMBER_TABLE, String.valueOf(member.getId()));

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
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when
        long grantedPurchaseId = raceTestSupport.runWhileWebhookGrantHoldsMemberRow(member.getId(), 1,
                () -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                        questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()));

        // then
        assertAll(
                () -> assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(readPaidTokenCount(member)).isOne(),
                () -> assertThat(tokenPurchaseRepository.findById(usablePurchase.getId()).orElseThrow()
                        .getRemainingCount()).isZero(),
                () -> assertThat(tokenPurchaseRepository.findById(grantedPurchaseId).orElseThrow()
                        .getRemainingCount()).isOne()
        );
    }

    @Test
    void 다음_질문을_해석하지_못하면_답변_토큰을_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildProceedWithObjectNextQuestion(),
                interview.getId()))
                .isInstanceOf(ExternalApiException.class)
                .hasMessage("Bedrock toolUse 파싱 실패: type=NextQuestionResponse");
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT);
        assertThat(questionRepository.countByInterview(interview)).isEqualTo(2);
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty();
    }

    @Test
    void 종합_피드백이_비어_면접을_끝내지_못하면_답변_토큰을_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);
        BedrockConverseResponse blankTotalFeedback = BedrockResponseFixtureBuilder.builder()
                .strengths(" ")
                .improvements(" ")
                .learningDirection(" ")
                .buildEnd();

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, blankTotalFeedback, interview.getId()))
                .isInstanceOf(ExternalApiException.class)
                .hasMessage("면접 종합 피드백 응답이 비어있습니다.");
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT);
        assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS);
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty();
    }

    /**
     * 면접 평가는 엔티티 변경으로 기록되어 UPDATE가 커밋 때로 미뤄진다. 차감과 저장은 한 트랜잭션이라 그 UPDATE가 실패하면 차감도
     * 함께 롤백된다. 종합 피드백 컬럼(VARCHAR 2000)을 넘겨 그 UPDATE를 실패시킨다.
     */
    @Test
    void 면접_평가를_저장하지_못하면_답변_토큰을_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(INITIAL_FREE_TOKEN_COUNT);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);
        BedrockConverseResponse tooLongTotalFeedback = BedrockResponseFixtureBuilder.builder()
                .strengths("가".repeat(TOTAL_FEEDBACK_MAX_LENGTH + 1))
                .buildEnd();

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, tooLongTotalFeedback, interview.getId()))
                .hasStackTraceContaining("total_feedback");
        assertThat(readFreeTokenCount(member)).isEqualTo(INITIAL_FREE_TOKEN_COUNT);
        assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS);
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty();
    }

    @Test
    void 토큰이_없으면_진행_결과를_저장하지_않는다() {
        // given
        Member member = saveMemberWithTokens(0);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildProceed(), interview.getId()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
        assertThat(questionRepository.countByInterview(interview)).isEqualTo(2);
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty();
    }

    @Test
    void 마지막_답변에_쓸_토큰이_없으면_면접을_끝내지_않고_회원_점수도_더하지_않는다() {
        // given
        Member member = saveMemberWithTokens(0);
        Interview interview = saveInterview(member);
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);
        QuestionAndAnswers questionAndAnswers = createQuestionAndAnswers(interview, curQuestion);

        // when & then
        assertThatThrownBy(() -> interviewProceedService.proceedOrEndInterviewByBedrockFlowAsync(member.getId(),
                questionAndAnswers, BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
        assertThat(readInterview(interview).getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS);
        assertThat(readMemberScore(member)).isZero();
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isEmpty();
    }

    // 비회원은 차감할 토큰도 점수를 더할 회원도 없다. 비회원 경로는 토큰 락과 차감 없이 진행 결과를 저장한다.
    @Test
    void 비회원_면접을_이어가면_다음_질문과_답변을_저장한다() {
        // given
        Interview interview = saveGuestInterview();
        Question curQuestion = saveCurrentQuestion(interview, 1);

        // when
        InterviewProceedResult result = interviewProceedService.proceedOrEndGuestInterviewByBedrockFlowAsync(
                createQuestionAndAnswers(interview, curQuestion),
                BedrockResponseFixtureBuilder.builder().buildProceed(), interview.getId());

        // then
        assertThat(result.isInProgress()).isTrue();
        assertThat(questionRepository.countByInterview(interview)).isEqualTo(3);
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent();
    }

    @Test
    void 비회원_면접의_마지막_답변이면_면접을_끝낸다() {
        // given
        Interview interview = saveGuestInterview();
        Question curQuestion = saveCurrentQuestion(interview, interview.getMaxQuestionCount() - 1);

        // when
        InterviewProceedResult result = interviewProceedService.proceedOrEndGuestInterviewByBedrockFlowAsync(
                createQuestionAndAnswers(interview, curQuestion),
                BedrockResponseFixtureBuilder.builder().buildEnd(), interview.getId());

        // then
        assertThat(result.isInProgress()).isFalse();
        Interview finishedInterview = readInterview(interview);
        assertThat(finishedInterview.getInterviewState()).isEqualTo(InterviewState.FINISHED);
        assertThat(finishedInterview.getTotalScore()).isNotNull();
        assertThat(answerRepository.findByQuestionId(curQuestion.getId())).isPresent();
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private Interview saveInterview(Member member) {
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        return interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(member)
                .rootQuestion(rootQuestion)
                .build());
    }

    private Interview saveGuestInterview() {
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        return interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(null)
                .guestIp("1.2.3.4")
                .rootQuestion(rootQuestion)
                .build());
    }

    // 앞의 질문 answeredQuestionCount개에 이미 답했고, 그다음 질문이 현재 질문인 상태를 만든다.
    private Question saveCurrentQuestion(Interview interview, int answeredQuestionCount) {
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

    private Interview readInterview(Interview interview) {
        return interviewRepository.findById(interview.getId()).orElseThrow();
    }

    private int readFreeTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount();
    }

    private int readPaidTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow().getTokenCount();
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
