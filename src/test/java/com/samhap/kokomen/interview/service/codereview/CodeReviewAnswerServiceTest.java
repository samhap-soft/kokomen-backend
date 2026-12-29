package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.answer.domain.AnswerRank.A;
import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.D;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.samhap.kokomen.auth.service.AuthService;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport.Pause;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenPurchaseFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewAnswerRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.codereview.CodeReviewAnswerService.AnswerDraft;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepCompletedResponse;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.EvaluatedComment;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.PointStatus;
import com.samhap.kokomen.interview.tool.CodeReviewTurn;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class CodeReviewAnswerServiceTest extends BaseTest {

    private static final String ANSWER = "두 요청이 동시에 재고 검사를 통과하면 둘 다 재고를 줄여요.";
    private static final String NEXT_QUESTION = "쿠폰을 적용하는 부분에서는 이 요청을 보낸 회원을 어떻게 확인하나요?";
    private static final String TOTAL_FEEDBACK = "트랜잭션과 쿠폰 검증을 짚었고 꼬리질문에도 근거를 들어 답했어요.";
    private static final String CHANGED_NICKNAME = "바꾼 닉네임";
    // 회원 단위 토큰 락(@DistributedLock(prefix = "token"))의 Redisson 락 이름. 저장 메서드와 토큰 구매·환불이 같은 락을 잡는다.
    private static final String TOKEN_LOCK_KEY_PREFIX = "lock:token:";
    private static final String MEMBER_TABLE = "member";
    private static final String CODE_REVIEW_INTERVIEW_TABLE = "code_review_interview";
    private static final String INTERVIEW_TABLE = "interview";
    // MySQL이 정규화한 SQL(DIGEST_TEXT)은 예약어인 member 테이블 이름을 따옴표 없이 대문자 MEMBER로 적는다.
    // 엔티티 변경으로 나가는 회원 UPDATE는 모든 컬럼을 이름 순서로 쓰므로 nickname이 SET의 첫 컬럼이다.
    private static final String MEMBER_ALL_COLUMN_UPDATE_DIGEST = "UPDATE MEMBER SET `nickname`%";
    private static final String MEMBER_UPDATE_DIGEST = "UPDATE MEMBER %";
    private static final String MEMBER_SCORE_ONLY_UPDATE_DIGEST = "UPDATE MEMBER %`greatest`%";

    @Autowired
    private CodeReviewAnswerService answerService;
    @Autowired
    private CodeReviewInterviewService codeReviewInterviewService;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private CodeReviewQuestionRepository questionRepository;
    @Autowired
    private CodeReviewAnswerRepository answerRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private TokenFacadeService tokenFacadeService;
    @Autowired
    private MemberService memberService;
    @Autowired
    private AuthService authService;
    @Autowired
    private MySqlPerformanceSchemaProbe performanceSchemaProbe;
    @Autowired
    private TokenPurchaseRepository tokenPurchaseRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 지금_질문이면_그_순번을_준다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);

        // when & then
        assertThat(answerService.precheck(interviewId, member.getId(), 2)).isEqualTo(2);
    }

    // 목과 같은 순서: 끝난 면접 → 리뷰 평가 전 → 질문 순번 → 평가 중.
    @Test
    void 답변_가능_검사는_끝난_면접_리뷰_단계_질문_순번_평가_중_순서로_409를_낸다() {
        // given
        Member member = saveMember(1);
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();
        Long reviewingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        Long pendingId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markPending(pendingId, 2);

        // when & then
        assertAll(
                () -> assertConflict(finishedId, member, 3, "이미 끝난 면접이에요."),
                () -> assertConflict(reviewingId, member, 1, "리뷰를 제출하고 평가가 끝난 뒤에 답할 수 있어요."),
                () -> assertConflict(followUpId, member, 1, "지금 질문이 아니에요."),
                () -> assertConflict(followUpId, member, 3, "지금 질문이 아니에요."),
                () -> assertConflict(followUpId, member, null, "지금 질문이 아니에요."),
                () -> assertConflict(pendingId, member, 2, "이미 답변을 제출했어요.")
        );
    }

    @Test
    void 지금_질문의_평가_상태를_읽지_못하면_503이다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(interviewId, 1), StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> answerService.precheck(interviewId, member.getId(), 1))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    // 평가 입력은 값만 담아 트랜잭션 밖에서 LLM을 불러도 지연 로딩이 없다. 이전 답변의 등급은 넣지 않는다.
    @Test
    void 준비는_리뷰_결과와_지난_턴과_이번_답변을_값으로_만든다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();

        // when
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, ANSWER);

        // then
        CodeReviewAnswerCommand command = draft.command();
        assertAll(
                () -> assertThat(draft.questionOrder()).isEqualTo(2),
                () -> assertThat(draft.content()).isEqualTo(ANSWER),
                () -> assertThat(draft.isLast()).isFalse(),
                () -> assertThat(command.problem().corePointNos()).containsExactly(1, 2, 3),
                () -> assertThat(command.review().points()).containsExactly(new PointStatus(1, true),
                        new PointStatus(2, false), new PointStatus(3, true)),
                () -> assertThat(command.review().comments())
                        .extracting(EvaluatedComment::commentNo, EvaluatedComment::verdict,
                                EvaluatedComment::matchedPointNos)
                        .containsExactly(tuple(1, CodeReviewCommentVerdict.MATCHED, List.of(3)),
                                tuple(2, CodeReviewCommentVerdict.MATCHED, List.of(1)),
                                tuple(3, CodeReviewCommentVerdict.VALID_EXTRA, List.of()),
                                tuple(4, CodeReviewCommentVerdict.INVALID, List.of()),
                                tuple(5, CodeReviewCommentVerdict.MINOR, List.of())),
                () -> assertThat(command.review().summary()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(command.previousTurns()).containsExactly(new CodeReviewTurn(1,
                        CodeReviewInterviewTestSupport.QUESTIONS.get(0),
                        CodeReviewInterviewTestSupport.ANSWERS.get(0))),
                () -> assertThat(command.currentTurn()).isEqualTo(new CodeReviewTurn(2,
                        CodeReviewInterviewTestSupport.QUESTIONS.get(1), ANSWER))
        );
    }

    // 답변 제출 준비도 새 시도의 LLM_PENDING을 그 트랜잭션 안에서 쓴다. 준비가 끝나면 면접 조회와 폴링은 앞 시도의 LLM_FAILED가 아니라
    // 채점 중을 본다(교차 리뷰 #8).
    @Test
    void 답변_제출_준비는_새_시도의_LLM_PENDING을_쓰고_그_시도_id를_돌려준다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);

        // when
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, ANSWER);

        // then
        assertAll(
                () -> assertThat(stateTestSupport.readRawValue(interviewId, 2))
                        .isEqualTo("LLM_PENDING:" + draft.attemptId()),
                () -> assertThat(answerService.findAnswerResult(interviewId, member.getId(), 2).proceedState())
                        .isEqualTo(InterviewProceedState.LLM_PENDING),
                () -> assertThat(codeReviewInterviewService.findInterview(interviewId, member.getId())
                        .curAnswerProceedState()).isEqualTo("LLM_PENDING")
        );
    }

    @Test
    void 첫_두_답변은_답변과_다음_질문을_저장하고_토큰_1개를_차감한다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 1, ANSWER);

        // when
        answerService.saveAnswer(draft, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION));

        // then
        CodeReviewInterview reloaded = reload(interviewId);
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded);
        assertAll(
                () -> assertThat(questions)
                        .extracting(CodeReviewQuestion::getQuestionOrder, CodeReviewQuestion::getContent)
                        .containsExactly(tuple(1, CodeReviewInterviewTestSupport.QUESTIONS.get(0)),
                                tuple(2, NEXT_QUESTION)),
                () -> assertThat(answerRepository.findByQuestion(questions.get(0))).get()
                        .extracting(CodeReviewAnswer::getContent, CodeReviewAnswer::getAnswerRank)
                        .containsExactly(ANSWER, B),
                () -> assertThat(reloaded.getInterview().getInterviewState()).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 리포트 점수 = round(100 × (0.5 × 2/3 + 0.5 × (B 0.75 + C 0.5 + C 0.5 + A 1.0) / 4)) = round(33.33 + 34.38) = 68
    // 등급 점수 합 = B 10 + C 0 + C 0 + A 20 = 30
    @Test
    void 마지막_답변은_면접을_끝내고_리포트_점수와_종합_피드백과_등급_점수_합을_저장하고_회원_점수에_더한다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when
        answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "마지막 피드백", TOTAL_FEEDBACK));

        // then
        CodeReviewInterview reloaded = reload(interviewId);
        Interview interview = interviewRepository.findById(interviewId).orElseThrow();
        assertAll(
                () -> assertThat(draft.isLast()).isTrue(),
                () -> assertThat(interview.getInterviewState()).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(interview.getFinishedAt()).isNotNull(),
                () -> assertThat(interview.getTotalFeedback()).isEqualTo(TOTAL_FEEDBACK),
                () -> assertThat(interview.getTotalScore()).isEqualTo(30),
                () -> assertThat(reloaded.getReportScore()).isEqualTo(68),
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded))
                        .hasSize(3),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isEqualTo(30),
                () -> assertThat(readTokenCount(member)).isZero()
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
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when
        raceTestSupport.runWhileTokenChargePaused(member.getId(),
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)),
                () -> memberService.updateProfile(new MemberAuth(member.getId()),
                        new ProfileUpdateRequest(CHANGED_NICKNAME)),
                MEMBER_TABLE);

        // then
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        assertAll(
                () -> assertThat(reloaded.getNickname()).isEqualTo(CHANGED_NICKNAME),
                () -> assertThat(reloaded.getProfileCompleted()).isTrue(),
                () -> assertThat(reloaded.getScore()).isEqualTo(30)
        );
    }

    /**
     * 탈퇴는 닉네임을 지우고 점수를 0으로 둔다. 마지막 답변 저장이 탈퇴 전에 읽은 회원 엔티티로 전 컬럼을 다시 쓰면 탈퇴한 회원의 닉네임이
     * 되살아나 랭킹과 공개 리포트에 다시 보인다. 저장은 점수 UPDATE로 회원 행을 쥔 채 차감 직전에 서므로, 탈퇴의 UPDATE는 그 행을 기다렸다가
     * 저장이 커밋한 뒤에 쓴다. 탈퇴가 읽어 둔 점수(0)와 견주어 점수 컬럼을 빼지 않고 늘 함께 써야, 저장이 더한 점수도 0이 된다.
     */
    @Test
    void 마지막_답변을_저장하는_사이_탈퇴하면_닉네임과_점수가_되살아나지_않는다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when
        boolean withdrawWaited = raceTestSupport.runWhileTokenChargePaused(member.getId(),
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)),
                () -> authService.withdraw(new MemberAuth(member.getId())),
                MEMBER_TABLE);

        // then
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        assertAll(
                () -> assertThat(withdrawWaited).isTrue(),
                () -> assertThat(reloaded.getNickname()).isNull(),
                () -> assertThat(reloaded.getScore()).isZero()
        );
    }

    /**
     * 토큰 구매는 토큰 락을 쥔 채 결제 승인(HTTP)을 기다리고, 승인 뒤 token_purchase INSERT의 FK 검사로 회원 행 S 락을 잡는다. 저장은
     * 트랜잭션을 시작하기 전에 토큰 락을 잡으므로, 구매가 락을 쥔 동안 DB 잠금을 하나도 쥐지 않고 기다린다(면접 행도 아직 잠그지 않았다).
     * 그래서 구매가 회원 행을 기다릴 일이 없고, 구매가 커밋해 락을 풀면 저장이 이어받는다. 락 대기(3초) 안에 이어받았는지 보려고 저장의
     * 결과도 함께 본다(넘기면 400 "현재 다른 요청을 처리 중입니다.").
     */
    @Test
    void 토큰_구매가_락을_쥔_동안_마지막_답변_저장은_DB_잠금_없이_기다린다() throws InterruptedException {
        // given
        Member member = saveMember(1);
        CodeReviewInterview codeReviewInterview = interviewTestSupport.saveEvaluatedReview(member, 2);
        Long interviewId = codeReviewInterview.getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        CountDownLatch confirmStarted = new CountDownLatch(1);
        CountDownLatch confirmReleased = new CountDownLatch(1);
        given(tosspaymentsClient.confirmPayment(any(), any())).willAnswer(invocation -> {
            confirmStarted.countDown();
            confirmReleased.await(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return createConfirmedTokenPaymentResponse();
        });
        ExecutorService executorService = Executors.newFixedThreadPool(2);
        try {
            Future<?> purchase = executorService.submit(
                    () -> tokenFacadeService.purchaseTokens(member.getId(), createTokenPurchaseRequest()));
            assertThat(confirmStarted.await(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS))
                    .isTrue();
            clearInvocations(redissonClient);

            // when
            Future<?> lastAnswer = executorService.submit(() -> answerService.saveLastAnswer(draft,
                    new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)));
            // 저장이 토큰 락을 요청한 뒤에 그때 쥔 면접 행 잠금을 세고 결제 승인을 끝낸다.
            verify(redissonClient, timeout(CodeReviewRaceTestSupport.TIMEOUT.toMillis()))
                    .getLock(TOKEN_LOCK_KEY_PREFIX + member.getId());
            long interviewRowLocksWhileWaiting = performanceSchemaProbe.countLocks(CODE_REVIEW_INTERVIEW_TABLE,
                    String.valueOf(codeReviewInterview.getId()));
            confirmReleased.countDown();

            // then
            assertThat(purchase).succeedsWithin(CodeReviewRaceTestSupport.TIMEOUT);
            assertThat(lastAnswer).succeedsWithin(CodeReviewRaceTestSupport.TIMEOUT);
            assertThat(interviewRowLocksWhileWaiting).isZero();
        } finally {
            // 단언이 중간에 실패해도 멈춰 둔 결제 승인을 풀고 두 작업이 끝나기를 기다려, 다음 테스트에 쓰기가 남지 않게 한다.
            confirmReleased.countDown();
            executorService.shutdown();
            if (!executorService.awaitTermination(CodeReviewRaceTestSupport.TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS)) {
                executorService.shutdownNow();
            }
        }
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().getInterviewState())
                        .isEqualTo(InterviewState.FINISHED),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isEqualTo(30),
                () -> assertThat(readTokenCount(member)).isEqualTo(TokenProduct.TOKEN_10.getTokenCount())
        );
    }

    // 차감과 답변 저장은 한 커밋이다. 차감한 뒤 저장의 커밋이 실패하면(연결 끊김, 장애 조치 등) 답변도 차감도 남지 않는다.
    @Test
    void 답변_저장이_차감_뒤_커밋에_실패하면_답변과_토큰이_그대로다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 1, ANSWER);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft,
                new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION)))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(questions).hasSize(1),
                () -> assertThat(answerRepository.findByQuestion(questions.get(0))).isEmpty(),
                () -> assertThat(readTokenCount(member)).isEqualTo(2)
        );
    }

    @Test
    void 마지막_답변_저장이_차감_뒤_커밋에_실패하면_면접이_끝나지_않고_토큰과_점수가_그대로다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft,
                new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isTrue(),
                () -> assertThat(reload(interviewId).getReportScore()).isNull(),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isZero(),
                () -> assertThat(readTokenCount(member)).isOne()
        );
    }

    // 커밋에 실패한 답변을 다시 내 저장하면(워커가 LLM_FAILED를 남기고 사용자가 다시 낸 경우) 그 단계의 토큰은 한 번만 빠진다.
    @Test
    void 커밋에_실패한_단계를_다시_저장하면_토큰을_한_번만_차감한다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        raceTestSupport.failCommitAfterTokenCharge(member.getId());
        AnswerDraft failedDraft = answerService.prepare(interviewId, member.getId(), 1, ANSWER);
        assertThatThrownBy(() -> answerService.saveAnswer(failedDraft,
                new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION)))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        stateTestSupport.markFailed(interviewId, 1, failedDraft.attemptId());

        // when
        AnswerDraft retriedDraft = answerService.prepare(interviewId, member.getId(), 1, ANSWER);
        answerService.saveAnswer(retriedDraft, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION));

        // then
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(questions).hasSize(2),
                () -> assertThat(answerRepository.findByQuestion(questions.get(0))).isPresent(),
                () -> assertThat(readTokenCount(member)).isOne()
        );
    }

    // 차감이 저장과 함께 롤백되면 손대지 않은 유료 구매는 그대로 환불할 수 있다. 차감만 따로 커밋되면 결과 없이 그 구매를 쓴 것이 되어
    // REFUNDABLE이 아니게 되고 환불도 못 한다.
    @Test
    void 롤백된_저장_뒤에도_그_구매는_환불할_수_있는_상태다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(0).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(1).build());
        TokenPurchase refundablePurchase = tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                .memberId(member.getId()).purchaseCount(1).state(TokenPurchaseState.REFUNDABLE).build());
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft,
                new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);

        // then
        assertAll(
                () -> assertThat(tokenPurchaseRepository.findById(refundablePurchase.getId()).orElseThrow()
                        .isRefundable()).isTrue(),
                () -> assertThat(tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow()
                        .getTokenCount()).isOne()
        );
    }

    // 차감과 저장이 한 커밋이므로 저장이 커밋될 때까지 이 회원의 토큰 락을 쥐고 있어야 한다. 커밋 전에 풀면 다음 락 보유자(구매·환불·다른
    // 차감)가 커밋 전의 잔액과 구매 건을 읽는다.
    @Test
    void 저장이_커밋될_때까지_토큰_락을_쥐고_있다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        Pause pause = raceTestSupport.pauseBeforeCommitAfterTokenCharge(member.getId());
        ExecutorService saver = Executors.newSingleThreadExecutor();
        try {
            Future<?> saving = saver.submit(() -> answerService.saveLastAnswer(draft,
                    new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)));
            assertThat(pause.awaitPaused()).isTrue();

            // when
            long tokenLocksBeforeCommit = redissonClient.getKeys()
                    .countExists(CodeReviewRaceTestSupport.tokenLockKey(member.getId()));
            pause.release();

            // then
            assertThat(saving).succeedsWithin(CodeReviewRaceTestSupport.TIMEOUT);
            assertThat(tokenLocksBeforeCommit).isOne();
        } finally {
            pause.release();
            saver.shutdown();
            if (!saver.awaitTermination(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                saver.shutdownNow();
            }
        }
    }

    // 잠금 순서는 code_review_interview 행 → 결과 행(면접 행 UPDATE 포함) → 회원 행(점수 UPDATE) → 토큰 행이다. 차감 직전에 세워 보면 면접
    // 행과 회원 행은 이미 쓰기 잠금이 걸려 있어야 한다. 결과를 flush하지 않으면 JPQL 점수 UPDATE는 회원 테이블의 대기 변경만 내보내 면접 행
    // UPDATE가 커밋 때(토큰 뒤)로 밀리고, 점수를 차감 뒤에 더하면 회원 행이 토큰 뒤로 간다.
    @Test
    void 마지막_답변_저장은_차감_직전에_면접_행과_회원_행을_이미_잠갔다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when
        List<Long> lockCounts = raceTestSupport.countRowLocksAtTokenCharge(member.getId(),
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)),
                INTERVIEW_TABLE, String.valueOf(interviewId), MEMBER_TABLE, String.valueOf(member.getId()));

        // then
        assertThat(lockCounts).allSatisfy(lockCount -> assertThat(lockCount).isPositive());
    }

    /**
     * 웹훅·결제 복구의 토큰 지급은 토큰 락 없이 token_purchase INSERT(FK 검사로 회원 행 S 락) → 유료 토큰 UPDATE 순서로 잠근다. 마지막 답변
     * 저장도 면접 행 → 회원 행 → 토큰 행 순서로 잠가야(점수 UPDATE를 차감 앞에) 두 트랜잭션이 엇갈리지 않는다. 지급이 회원 행 S 락을 쥔 동안
     * 저장이 그 행을 기다리게 한 뒤 지급을 끝낸다. 무료 토큰을 0으로 두어 차감이 유료 토큰 행을 잠그게 한다.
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
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when
        long grantedPurchaseId = raceTestSupport.runWhileWebhookGrantHoldsMemberRow(member.getId(), 1,
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)));

        // then
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isFalse(),
                () -> assertThat(tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow()
                        .getTokenCount()).isOne(),
                () -> assertThat(tokenPurchaseRepository.findById(usablePurchase.getId()).orElseThrow()
                        .getRemainingCount()).isZero(),
                () -> assertThat(tokenPurchaseRepository.findById(grantedPurchaseId).orElseThrow()
                        .getRemainingCount()).isOne()
        );
    }

    // 저장 메서드를 바깥 트랜잭션 안에서 부르면 메서드가 끝날 때 토큰 락이 풀리고, 바깥 트랜잭션은 그 뒤에 커밋한다. 커밋 직전에 락을 쥐고
    // 있는지 다시 보므로 이 커밋은 실패하고 답변과 차감이 함께 롤백된다.
    @Test
    void 바깥_트랜잭션_안에서_저장을_부르면_커밋_때_실패하고_결과와_토큰이_그대로다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 1, ANSWER);

        // when & then
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> answerService.saveAnswer(draft,
                new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION))))
                .isInstanceOf(IllegalStateException.class);
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(questions).hasSize(1),
                () -> assertThat(answerRepository.findByQuestion(questions.get(0))).isEmpty(),
                () -> assertThat(readTokenCount(member)).isEqualTo(2)
        );
    }

    // 회원 점수는 점수 컬럼만 바꾸는 UPDATE 한 번으로 더한다. 엔티티 변경으로 더하면 닉네임·프로필 완료까지 쓰는 UPDATE가 나가고,
    // @DynamicUpdate를 붙여도 읽은 점수에 더한 값을 쓴다(0 하한을 SQL이 정하지 않는다).
    @Test
    void 마지막_답변을_저장하면_회원_행은_점수만_UPDATE한다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        long allColumnUpdatesBefore = performanceSchemaProbe.countStatements(MEMBER_ALL_COLUMN_UPDATE_DIGEST);
        long memberUpdatesBefore = performanceSchemaProbe.countStatements(MEMBER_UPDATE_DIGEST);
        long scoreOnlyUpdatesBefore = performanceSchemaProbe.countStatements(MEMBER_SCORE_ONLY_UPDATE_DIGEST);

        // when
        answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK));

        // then
        assertAll(
                () -> assertThat(performanceSchemaProbe.countStatements(MEMBER_ALL_COLUMN_UPDATE_DIGEST)
                        - allColumnUpdatesBefore).isZero(),
                () -> assertThat(performanceSchemaProbe.countStatements(MEMBER_UPDATE_DIGEST) - memberUpdatesBefore)
                        .isOne(),
                () -> assertThat(performanceSchemaProbe.countStatements(MEMBER_SCORE_ONLY_UPDATE_DIGEST)
                        - scoreOnlyUpdatesBefore).isOne(),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isEqualTo(30)
        );
    }

    @Test
    void 토큰이_없으면_답변을_저장하지_않는다() {
        // given
        Member member = saveMember(0);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(D, "피드백",
                TOTAL_FEEDBACK))).isInstanceOf(BadRequestException.class);
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isTrue(),
                () -> assertThat(reload(interviewId).getReportScore()).isNull(),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isZero()
        );
    }

    // 시도 id로 거르지 못한 앞 시도도(Redis 장애 조치로 새 시도의 기록을 잃어 앞 시도가 지금 시도로 보이는 경우) 그 질문에 이미 답이
    // 저장됐으면 지금 질문이 아니다.
    @Test
    void 저장할_때_지금_질문이_아니면_저장하지_않는다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        AnswerDraft second = answerService.prepare(interviewId, member.getId(), 1, "다른 탭의 답변");
        stateTestSupport.expire(interviewId, 1);
        AnswerDraft first = answerService.prepare(interviewId, member.getId(), 1, ANSWER);
        answerService.saveAnswer(first, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION));
        stateTestSupport.markPending(interviewId, 1, second.attemptId());

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(second, new CodeReviewAnswerEvaluation(A, "피드백", "질문")))
                .isInstanceOf(ConflictException.class)
                .hasMessage("지금 질문이 아니에요.");
        assertThat(readTokenCount(member)).isEqualTo(1);
    }

    // 진행 락과 채점 상태가 TTL로 풀린 뒤 같은 질문에 고친 답을 다시 냈으면, 앞 시도의 채점이 늦게 끝나도 저장·차감하지 않는다. 고친 답이
    // 저장된다(교차 리뷰 #2).
    @Test
    void 같은_질문에_다시_낸_답이_있으면_앞_시도의_채점은_저장하지_않고_지금_시도의_채점을_저장한다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        AnswerDraft stale = answerService.prepare(interviewId, member.getId(), 2, ANSWER);
        stateTestSupport.expire(interviewId, 2);
        AnswerDraft current = answerService.prepare(interviewId, member.getId(), 2, "고친 답변");

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(stale,
                new CodeReviewAnswerEvaluation(A, "앞 시도의 피드백", "앞 시도의 다음 질문")))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertThat(readTokenCount(member)).isEqualTo(2);
        answerService.saveAnswer(current, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION));
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(answerRepository.findByQuestion(questions.get(1))).get()
                        .extracting(CodeReviewAnswer::getContent, CodeReviewAnswer::getAnswerRank)
                        .containsExactly("고친 답변", B),
                () -> assertThat(questions).extracting(CodeReviewQuestion::getContent).last()
                        .isEqualTo(NEXT_QUESTION),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 마지막_질문에_다시_낸_답이_있으면_앞_시도의_채점으로_면접을_끝내지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft stale = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        stateTestSupport.expire(interviewId, 3);
        AnswerDraft current = answerService.prepare(interviewId, member.getId(), 3, "고친 답변");

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(stale,
                new CodeReviewEndEvaluation(A, "앞 시도의 피드백", "앞 시도의 종합 피드백")))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isTrue(),
                () -> assertThat(reload(interviewId).getReportScore()).isNull(),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isZero(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
        answerService.saveLastAnswer(current, new CodeReviewEndEvaluation(D, "피드백", TOTAL_FEEDBACK));
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().getTotalFeedback())
                        .isEqualTo(TOTAL_FEEDBACK),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    // 진행 락과 채점 상태가 TTL로 풀린 뒤 같은 질문에 다시 낸 답의 준비가, 앞 시도의 저장이 커밋되기 직전에 지금 질문을 읽으면 그 답도
    // 받는다(202). 앞 시도의 답이 저장되고 받은 답은 채점 뒤 버려진다(교차 리뷰 #2). 준비도 같은 code_review_interview 행을 잠가, 앞 저장이
    // 커밋될 때까지 기다린 뒤 이미 답한 질문을 보고 409로 끝난다. 앞 저장은 토큰 차감 직전(flush 뒤)에 세우므로 자기 쓰기로도 그 행을 쥐고
    // 있어, 이 두 테스트는 준비 쪽 잠금을 고정한다. 저장 쪽 잠금은 아래 테스트가 고정한다.
    @Test
    void 답변_저장이_커밋되기_전에_같은_질문에_다시_낸_답은_커밋을_기다리고_409다() throws Exception {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, ANSWER);

        // when & then
        raceResubmissionWith(interviewId, member, 2,
                () -> answerService.saveAnswer(draft, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION)),
                "지금 질문이 아니에요.");
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(answerRepository.findByQuestion(questions.get(1))).get()
                        .extracting(CodeReviewAnswer::getContent).isEqualTo(ANSWER),
                () -> assertThat(questions).hasSize(3),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 마지막_답변_저장이_커밋되기_전에_다시_낸_답은_커밋을_기다리고_409다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when & then
        raceResubmissionWith(interviewId, member, 3,
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)),
                "이미 끝난 면접이에요.");
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().getTotalFeedback())
                        .isEqualTo(TOTAL_FEEDBACK),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isEqualTo(30),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    // 답변 저장도 처음부터 면접 행을 잠근다. 앞 저장을 행 잠금 직후(첫 시도 확인 전, 아무것도 쓰기 전)에 세우면 같은 질문에 다시 낸 답의
    // 준비는 그 잠금을 기다리고, 앞 저장이 커밋한 뒤 이미 답한 질문을 보고 409다(교차 리뷰 #3).
    @Test
    void 답변_저장은_처음부터_면접_행을_잠가_다시_낸_답이_기다린다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, ANSWER);

        // when & then
        assertResubmissionWaitsForSaveLock(interviewId, member, 2,
                () -> answerService.saveAnswer(draft, new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION)),
                "지금 질문이 아니에요.");
        assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId)))
                .hasSize(3);
    }

    // 마지막 답변 저장은 행을 처음 잠그는 쓰기가 flush의 면접 UPDATE다(차감 직전 확인 뒤). 처음부터 잠그지 않으면 그 사이 채점 상태가 TTL로
    // 사라졌을 때 다시 낸 답의 준비가 행을 잡고 끝나지 않은 면접을 보아 202를 받고, 앞 답이 면접을 끝낸 뒤 그 답은 버려진다.
    @Test
    void 마지막_답변_저장은_처음부터_면접_행을_잠가_다시_낸_답이_기다린다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);

        // when & then
        assertResubmissionWaitsForSaveLock(interviewId, member, 3,
                () -> answerService.saveLastAnswer(draft, new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)),
                "이미 끝난 면접이에요.");
        assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isFalse();
    }

    // 지금 시도인지는 행 잠금 직후와 차감 직전에 두 번 본다. 그 사이 채점 상태가 TTL로 사라졌으면 차감 직전 확인에서 낡은 시도로 보고
    // 저장·차감하지 않는다(교차 리뷰 #2 "저장 직전에 다시 확인").
    @Test
    void 답변을_저장하는_사이_채점_상태가_사라지면_차감_직전_확인에서_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 2, ANSWER);
        raceTestSupport.beforeStateRead(interviewId, 2, 2, () -> stateTestSupport.expire(interviewId, 2));

        // when & then
        assertThatThrownBy(() -> answerService.saveAnswer(draft,
                new CodeReviewAnswerEvaluation(B, "피드백", NEXT_QUESTION)))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reload(interviewId));
        assertAll(
                () -> assertThat(questions).hasSize(2),
                () -> assertThat(answerRepository.findByQuestion(questions.get(1))).isEmpty(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 마지막_답변을_저장하는_사이_채점_상태가_사라지면_차감_직전_확인에서_면접을_끝내지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        AnswerDraft draft = answerService.prepare(interviewId, member.getId(), 3, ANSWER);
        raceTestSupport.beforeStateRead(interviewId, 3, 2, () -> stateTestSupport.expire(interviewId, 3));

        // when & then
        assertThatThrownBy(() -> answerService.saveLastAnswer(draft,
                new CodeReviewEndEvaluation(A, "피드백", TOTAL_FEEDBACK)))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertAll(
                () -> assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isTrue(),
                () -> assertThat(reload(interviewId).getReportScore()).isNull(),
                () -> assertThat(memberRepository.findById(member.getId()).orElseThrow().getScore()).isZero(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 답이_저장된_질문의_결과는_그_답을_처리한_결과다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThat(answerService.findAnswerResult(interviewId, member.getId(), 1)).isEqualTo(
                        new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED, InterviewState.IN_PROGRESS,
                                CodeReviewStage.FOLLOW_UP, CodeReviewInterviewTestSupport.ANSWER_RANKS.get(0), 2,
                                CodeReviewInterviewTestSupport.QUESTIONS.get(1))),
                () -> assertThat(answerService.findAnswerResult(interviewId, member.getId(), 3)).isEqualTo(
                        new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED, InterviewState.FINISHED,
                                CodeReviewStage.FOLLOW_UP, CodeReviewInterviewTestSupport.ANSWER_RANKS.get(2), null,
                                null))
        );
    }

    // 현재 질문인데 제출 기록이 없으면 LLM_FAILED다(목과 시스템 설계가 같다). 다시 낼 수 있다는 뜻이다.
    @Test
    void 답이_없는_지금_질문은_평가_중이면_LLM_PENDING이고_실패했거나_기록이_없으면_LLM_FAILED다() {
        // given
        Member member = saveMember(1);
        Long pendingId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markPending(pendingId, 1);
        Long failedId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markFailed(failedId, 1);
        Long noneId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThat(answerService.findAnswerResult(pendingId, member.getId(), 1).proceedState())
                        .isEqualTo(InterviewProceedState.LLM_PENDING),
                () -> assertThat(answerService.findAnswerResult(failedId, member.getId(), 1).proceedState())
                        .isEqualTo(InterviewProceedState.LLM_FAILED),
                () -> assertThat(answerService.findAnswerResult(noneId, member.getId(), 1).proceedState())
                        .isEqualTo(InterviewProceedState.LLM_FAILED)
        );
    }

    @Test
    void 아직_없는_질문이나_숫자가_아닌_순번은_404다() {
        // given
        Member member = saveMember(1);
        Long reviewingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        // when & then
        for (Object[] request : List.of(new Object[]{reviewingId, 1}, new Object[]{followUpId, 2},
                new Object[]{followUpId, 4}, new Object[]{followUpId, null})) {
            assertThatThrownBy(() -> answerService.findAnswerResult((Long) request[0], member.getId(),
                    (Integer) request[1]))
                    .isInstanceOf(NotFoundException.class)
                    .hasMessage("질문을 찾을 수 없어요.");
        }
    }

    // 목과 같이 면접(404)과 소유자(403)를 질문 순번보다 먼저 본다. 숫자가 아닌 순번(null)도 그 뒤에 404 "질문을 찾을 수 없어요."다.
    @Test
    void 숫자가_아닌_순번이어도_면접과_소유자를_먼저_본다() {
        // given
        Member member = saveMember(1);
        Member other = saveMember(1);
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(followUpId + 1000, member.getId(), null))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage("면접을 찾을 수 없어요."),
                () -> assertThatThrownBy(() -> answerService.findAnswerResult(followUpId, other.getId(), null))
                        .isInstanceOf(ForbiddenException.class)
        );
    }

    /**
     * 앞 시도의 저장(save)을 토큰 차감 직전(flush 뒤, 커밋 전)에 세우고, 채점 상태가 TTL로 사라진 뒤 같은 질문에 다시 낸 답의 준비를
     * 시작한다. 그 준비가 지금 질문을 읽었거나 행 잠금을 기다리기 시작하면 앞 저장을 풀고, 다시 낸 답의 준비가 409(message)로 끝나는지 본다.
     */
    private void raceResubmissionWith(Long interviewId, Member member, int questionOrder, Runnable save,
                                      String message) throws Exception {
        Pause pause = raceTestSupport.pauseTokenCharge(member.getId());
        CountDownLatch resubmissionRead = raceTestSupport.signalStateRead(interviewId, questionOrder);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService resubmitter = CodeReviewRaceTestSupport.newResubmissionExecutor();
        try {
            Future<?> saving = worker.submit(save);
            assertThat(pause.awaitPaused()).isTrue();
            stateTestSupport.expire(interviewId, questionOrder);
            Future<AnswerDraft> resubmission = resubmitter.submit(
                    () -> answerService.prepare(interviewId, member.getId(), questionOrder, "고친 답변"));
            raceTestSupport.awaitReadOrRowLockWait(resubmissionRead);
            pause.release();

            saving.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> resubmission.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS))
                    .hasCauseInstanceOf(ConflictException.class)
                    .hasRootCauseMessage(message);
        } finally {
            pause.release();
            worker.shutdown();
            resubmitter.shutdown();
        }
    }

    /**
     * 앞 시도의 저장(save)을 행 잠금 직후(첫 시도 확인 전, 아무것도 쓰기 전)에 세우고 같은 질문에 다시 낸 답의 준비를 시작한다. 그 준비가
     * 끝나지 않고 행 잠금을 기다리는지 보고, 앞 저장을 풀어 그 준비가 409(message)로 끝나는지 본다.
     */
    private void assertResubmissionWaitsForSaveLock(Long interviewId, Member member, int questionOrder, Runnable save,
                                                    String message) throws Exception {
        Pause pause = raceTestSupport.pauseFirstStateRead(interviewId, questionOrder);
        ExecutorService worker = CodeReviewRaceTestSupport.newWorkerExecutor();
        ExecutorService resubmitter = CodeReviewRaceTestSupport.newResubmissionExecutor();
        try {
            Future<?> saving = worker.submit(save);
            assertThat(pause.awaitPaused()).isTrue();
            Future<AnswerDraft> resubmission = resubmitter.submit(
                    () -> answerService.prepare(interviewId, member.getId(), questionOrder, "고친 답변"));
            raceTestSupport.awaitDoneOrRowLockWait(resubmission);

            assertThat(resubmission.isDone()).isFalse();
            pause.release();
            saving.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> resubmission.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS))
                    .hasCauseInstanceOf(ConflictException.class)
                    .hasRootCauseMessage(message);
        } finally {
            pause.release();
            worker.shutdown();
            resubmitter.shutdown();
        }
    }

    private void assertConflict(Long interviewId, Member member, Integer questionOrder, String message) {
        assertThatThrownBy(() -> answerService.precheck(interviewId, member.getId(), questionOrder))
                .isInstanceOf(ConflictException.class)
                .hasMessage(message);
    }

    private CodeReviewInterview reload(Long interviewId) {
        return codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow();
    }

    private Member saveMember(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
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

    private int readTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount()
                + tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow().getTokenCount();
    }
}
