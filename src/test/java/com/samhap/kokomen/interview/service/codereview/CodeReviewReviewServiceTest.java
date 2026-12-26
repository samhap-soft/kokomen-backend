package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.global.exception.ServiceUnavailableException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewEvaluationFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport.Pause;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.codereview.CodeReviewReviewService.ReviewDraft;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepCompletedResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepResultResponse;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class CodeReviewReviewServiceTest extends BaseTest {

    private static final CodeReviewSubmission SUBMISSION = new CodeReviewSubmission(
            CodeReviewInterviewTestSupport.REVIEW_COMMENTS, CodeReviewInterviewTestSupport.REVIEW_SUMMARY);
    private static final CodeReviewSubmission RESUBMISSION = new CodeReviewSubmission(List.of(
            new Comment(1, 30, 34, "두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요.")), "다시 낸 총평");
    private static final int REVIEW_STEP = CodeReviewProceedStateStore.REVIEW_STEP;
    // MySQL이 정규화한 SQL(DIGEST_TEXT). 별칭을 쓰는 DELETE 모양도 잡도록 넓게 본다.
    private static final String COMMENT_DELETE_DIGEST = "DELETE %code_review_comment%";

    @Autowired
    private CodeReviewReviewService reviewService;
    @Autowired
    private CodeReviewInterviewService codeReviewInterviewService;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;
    @Autowired
    private MySqlPerformanceSchemaProbe performanceSchemaProbe;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private CodeReviewCommentRepository commentRepository;
    @Autowired
    private CodeReviewCorePointResultRepository corePointResultRepository;
    @Autowired
    private CodeReviewQuestionRepository questionRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 리뷰를_내기_전이나_평가에_실패했거나_기록이_사라진_리뷰는_낼_수_있고_코드_줄_수를_준다() {
        // given
        Member member = saveMember(1);
        Long writingId = interviewTestSupport.saveInterview(member).getInterview().getId();
        Long failedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long expiredId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThat(reviewService.precheck(writingId, member.getId()))
                        .isEqualTo(CodeReviewSeedProblem.LINE_COUNT),
                () -> assertThat(reviewService.precheck(failedId, member.getId())).isEqualTo(63),
                () -> assertThat(reviewService.precheck(expiredId, member.getId())).isEqualTo(63)
        );
    }

    // 평가 중에 다시 내면(다른 탭, 중복 요청) 목과 같이 409다. 평가를 저장하기 전에 보인 COMPLETED도 평가 중이다.
    @Test
    void 평가_중인_리뷰와_평가가_끝난_리뷰와_끝난_면접에는_리뷰를_내지_못한다() {
        // given
        Member member = saveMember(1);
        Long pendingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(pendingId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long justCompletedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markCompleted(justCompletedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long evaluatedId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when & then
        for (Long interviewId : List.of(pendingId, justCompletedId, evaluatedId, finishedId)) {
            assertThatThrownBy(() -> reviewService.precheck(interviewId, member.getId()))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("이미 리뷰를 제출했어요.");
        }
        // 락 안의 준비도 같은 검사로 거절하고, 평가 중인 시도의 LLM_PENDING을 건드리지 않는다.
        assertThatThrownBy(() -> reviewService.prepare(pendingId, member.getId(), SUBMISSION))
                .isInstanceOf(ConflictException.class)
                .hasMessage("이미 리뷰를 제출했어요.");
        assertThat(stateTestSupport.readRawValue(pendingId, REVIEW_STEP))
                .isEqualTo("LLM_PENDING:" + CodeReviewProceedStateTestSupport.ATTEMPT_ID);
    }

    @Test
    void 없는_면접은_404이고_다른_회원의_면접은_403이다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> reviewService.precheck(interviewId + 1000, member.getId()))
                        .isInstanceOf(NotFoundException.class),
                () -> assertThatThrownBy(() -> reviewService.precheck(interviewId, saveMember(1).getId()))
                        .isInstanceOf(ForbiddenException.class)
        );
    }

    @Test
    void 낸_리뷰의_평가_상태를_읽지_못하면_503이다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getBucket(
                CodeReviewProceedStateStore.createKey(interviewId, CodeReviewProceedStateStore.REVIEW_STEP),
                StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> reviewService.precheck(interviewId, member.getId()))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void 준비는_리뷰_제출본을_저장하고_평가_입력을_값으로_만든다() {
        // given
        Member member = saveMember(1);
        CodeReviewInterview codeReviewInterview = interviewTestSupport.saveInterview(member);
        Long interviewId = codeReviewInterview.getInterview().getId();

        // when
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // then
        CodeReviewReviewCommand command = draft.command();
        CodeReviewProblemContext problem = command.problem();
        assertAll(
                () -> assertThat(draft.interviewId()).isEqualTo(interviewId),
                () -> assertThat(draft.memberId()).isEqualTo(member.getId()),
                () -> assertThat(command.comments()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_COMMENTS),
                () -> assertThat(command.summary()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(problem.sourceCode()).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE),
                () -> assertThat(problem.corePointNos()).containsExactly(1, 2, 3),
                () -> assertThat(reloadInterview(interviewId).getReviewSummary())
                        .isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(reloadComments(interviewId))
                        .extracting(CodeReviewComment::getCommentNo, CodeReviewComment::getStartLine,
                                CodeReviewComment::isEvaluated)
                        .containsExactly(tuple(2, 23, false), tuple(3, 28, false), tuple(4, 37, false),
                                tuple(1, 41, false), tuple(5, 49, false)),
                () -> assertThat(draft.toString()).doesNotContain(CodeReviewSeedProblem.CORE_POINTS.get(0)
                        .description())
        );
    }

    // 실패한 리뷰를 다시 내면 새 제출 기준으로 1부터 다시 붙이고 이전 코멘트는 남기지 않는다.
    @Test
    void 다시_낸_리뷰는_이전_코멘트를_지우고_새_번호로_저장한다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        CodeReviewSubmission resubmission = new CodeReviewSubmission(List.of(
                new Comment(1, 30, 34, "두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요."),
                new Comment(2, 10, 10, "빈 줄이에요.")), "");

        // when
        reviewService.prepare(interviewId, member.getId(), resubmission);

        // then
        assertAll(
                () -> assertThat(reloadComments(interviewId))
                        .extracting(CodeReviewComment::getCommentNo, CodeReviewComment::getStartLine,
                                CodeReviewComment::getBody)
                        .containsExactly(tuple(2, 10, "빈 줄이에요."),
                                tuple(1, 30, "두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요.")),
                () -> assertThat(reloadInterview(interviewId).getReviewSummary()).isEmpty()
        );
    }

    // 첫 제출에는 지울 코멘트가 없다. 그때도 DELETE를 보내면 MySQL(REPEATABLE READ)이 빈 인덱스 구간에 갭 락을 걸어, 같은 구간에
    // 첫 코멘트를 넣는 다른 면접과 교착할 수 있다(교차 리뷰 #5). 앞 리뷰가 있을 때만 지운다.
    @Test
    void 첫_리뷰_제출은_코멘트를_지우는_DELETE를_보내지_않는다() {
        // given
        Member member = saveMember(1);
        Long firstId = interviewTestSupport.saveInterview(member).getInterview().getId();
        Long retriedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(retriedId, REVIEW_STEP);

        // when
        long firstDeletes = countCommentDeletes(() -> reviewService.prepare(firstId, member.getId(), SUBMISSION));
        long retriedDeletes = countCommentDeletes(
                () -> reviewService.prepare(retriedId, member.getId(), RESUBMISSION));

        // then
        assertAll(
                () -> assertThat(firstDeletes).isZero(),
                () -> assertThat(retriedDeletes).isOne(),
                () -> assertThat(reloadComments(firstId)).hasSize(5),
                () -> assertThat(reloadComments(retriedId)).extracting(CodeReviewComment::getBody)
                        .containsExactly("두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요.")
        );
    }

    // 새 제출본이 커밋돼 보이는 순간에는 이미 새 시도의 LLM_PENDING이다. 그사이 면접 조회와 폴링이 앞 시도의 LLM_FAILED나 빈 기록
    // (제출본이 있으면 실패로 읽는다)을 보지 않는다(교차 리뷰 #8). 준비 트랜잭션이 커밋한 직후 다른 스레드에서 두 조회를 부른다.
    @Test
    void 리뷰_제출본이_커밋되는_순간에는_이미_새_시도의_LLM_PENDING이다() throws Exception {
        // given
        Member member = saveMember(1);
        Long firstId = interviewTestSupport.saveInterview(member).getInterview().getId();
        Long retriedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(retriedId, REVIEW_STEP);
        AtomicReference<List<String>> firstAtCommit = probeRightAfterCommit(firstId, member);
        AtomicReference<List<String>> retriedAtCommit = probeRightAfterCommit(retriedId, member);

        // when
        ReviewDraft first = reviewService.prepare(firstId, member.getId(), SUBMISSION);
        ReviewDraft retried = reviewService.prepare(retriedId, member.getId(), RESUBMISSION);

        // then
        assertAll(
                () -> assertThat(firstAtCommit.get()).containsExactly(
                        CodeReviewInterviewTestSupport.REVIEW_SUMMARY, "LLM_PENDING", "LLM_PENDING"),
                () -> assertThat(retriedAtCommit.get()).containsExactly("다시 낸 총평", "LLM_PENDING", "LLM_PENDING"),
                () -> assertThat(stateTestSupport.readRawValue(firstId, REVIEW_STEP))
                        .isEqualTo("LLM_PENDING:" + first.attemptId()),
                () -> assertThat(stateTestSupport.readRawValue(retriedId, REVIEW_STEP))
                        .isEqualTo("LLM_PENDING:" + retried.attemptId())
        );
    }

    // 준비가 실패하면(여기서는 코멘트 저장이 유니크 제약에 걸린다) 새 시도의 LLM_PENDING을 지운다. 그 값이 덮은 앞 시도의 LLM_FAILED도
    // 되살리지 않는다. 제출본은 앞 것 그대로라 폴링은 다시 낼 수 있는 실패(기록 없음)로 본다.
    @Test
    void 리뷰_제출_준비가_실패하면_새_시도의_LLM_PENDING을_지우고_앞_제출본은_그대로다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(interviewId, REVIEW_STEP);
        CodeReviewSubmission duplicatedCommentNo = new CodeReviewSubmission(List.of(
                new Comment(1, 30, 34, "두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요."),
                new Comment(1, 41, 45, "쿠폰 소유자를 확인하지 않아요.")), "다시 낸 총평");

        // when & then
        assertThatThrownBy(() -> reviewService.prepare(interviewId, member.getId(), duplicatedCommentNo))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertAll(
                () -> assertThat(stateTestSupport.readRawValue(interviewId, REVIEW_STEP)).isNull(),
                () -> assertThat(reloadInterview(interviewId).getReviewSummary())
                        .isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(reloadComments(interviewId)).hasSize(5),
                () -> assertThat(proceedState(interviewId, member)).isEqualTo(InterviewProceedState.LLM_FAILED)
        );
    }

    @Test
    void 평가를_저장하면_판정과_핵심_포인트_결과와_첫_질문을_남기고_꼬리질문_단계가_되며_토큰_1개를_차감한다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when
        reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review());

        // then
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(reloaded.getReviewAnswerRank()).isEqualTo(AnswerRank.B),
                () -> assertThat(reloaded.getReviewFeedback())
                        .isEqualTo(CodeReviewInterviewTestSupport.REVIEW_FEEDBACK),
                () -> assertThat(reloadComments(interviewId))
                        .extracting(CodeReviewComment::getCommentNo, CodeReviewComment::getVerdict,
                                CodeReviewComment::getMatchedPointNos)
                        .containsExactly(tuple(2, CodeReviewCommentVerdict.MATCHED, List.of(1)),
                                tuple(3, CodeReviewCommentVerdict.VALID_EXTRA, List.of()),
                                tuple(4, CodeReviewCommentVerdict.INVALID, List.of()),
                                tuple(1, CodeReviewCommentVerdict.MATCHED, List.of(3)),
                                tuple(5, CodeReviewCommentVerdict.MINOR, List.of())),
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(reloaded))
                        .extracting(result -> result.isFound()).containsExactly(true, false, true),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded))
                        .singleElement().satisfies(question -> {
                            assertThat(question.getQuestionOrder()).isEqualTo(1);
                            assertThat(question.getContent())
                                    .isEqualTo(CodeReviewInterviewTestSupport.QUESTIONS.get(0));
                        }),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 차감이 실패하면(다른 탭에서 토큰을 다 쓴 경우) 평가도 함께 롤백되고 리뷰는 평가 전으로 남는다.
    @Test
    void 토큰이_없으면_평가를_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        setTokenCount(member, 0);

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(BadRequestException.class);
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloadComments(interviewId)).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(reloaded)).isEmpty(),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded))
                        .isEmpty()
        );
    }

    // 차감과 평가 저장은 한 커밋이다. 차감한 뒤 저장의 커밋이 실패하면(연결 끊김, 장애 조치 등) 평가도 차감도 남지 않는다.
    @Test
    void 평가_저장이_차감_뒤_커밋에_실패하면_토큰이_그대로다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        raceTestSupport.failCommitAfterTokenCharge(member.getId());

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloadComments(interviewId)).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(readTokenCount(member)).isEqualTo(2)
        );
    }

    // 커밋에 실패한 평가를 다시 내 저장하면(워커가 LLM_FAILED를 남기고 사용자가 다시 낸 경우) 그 단계의 토큰은 한 번만 빠진다.
    @Test
    void 커밋에_실패한_단계를_다시_저장하면_토큰을_한_번만_차감한다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        raceTestSupport.failCommitAfterTokenCharge(member.getId());
        ReviewDraft failedDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        assertThatThrownBy(() -> reviewService.saveEvaluation(failedDraft, CodeReviewEvaluationFixture.review()))
                .hasMessage(CodeReviewRaceTestSupport.INJECTED_COMMIT_FAILURE);
        stateTestSupport.markFailed(interviewId, REVIEW_STEP, failedDraft.attemptId());

        // when
        ReviewDraft retriedDraft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        reviewService.saveEvaluation(retriedDraft, CodeReviewEvaluationFixture.review());

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(
                        reloadInterview(interviewId))).hasSize(1),
                () -> assertThat(readTokenCount(member)).isOne()
        );
    }

    // 시도 id로 거르지 못한 앞 평가도(Redis 장애 조치로 새 시도의 기록을 잃어 앞 시도가 지금 시도로 보이는 경우) 저장된 제출본과 맞지
    // 않으면 저장하지 않는다.
    @Test
    void 평가한_제출본과_저장된_제출본의_코멘트가_다르면_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        resubmitAndKeepOldAttemptCurrent(draft, member, new CodeReviewSubmission(
                List.of(new Comment(1, 1, 1, "다시 낸 리뷰")), "다시 낸 총평"));

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW);
    }

    // 프론트의 다시 제출은 면접 조회의 코멘트를 시작 줄 순서로 보내고 서버는 그 순서로 번호를 다시 붙인다. 코멘트 수가 같아도 번호마다
    // 다른 코멘트라, 앞 평가의 판정을 번호로 붙이면 판정이 엉뚱한 코멘트에 간다.
    @Test
    void 같은_수의_코멘트를_다른_순서로_다시_냈으면_앞_평가를_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        resubmitAndKeepOldAttemptCurrent(draft, member, new CodeReviewSubmission(
                renumberByStartLine(CodeReviewInterviewTestSupport.REVIEW_COMMENTS),
                CodeReviewInterviewTestSupport.REVIEW_SUMMARY));

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloadComments(interviewId)).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(reloaded)).isEmpty(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // found_in_summary는 총평으로 판정하므로 총평이 바뀐 제출본에도 앞 평가를 붙이지 않는다.
    @Test
    void 총평만_바꿔_다시_냈어도_앞_평가를_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        resubmitAndKeepOldAttemptCurrent(draft, member, new CodeReviewSubmission(
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "다시 낸 총평"));

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 진행 락과 평가 상태가 TTL로 풀린 뒤 다시 냈으면, 글과 순서가 같은 제출본이어도 앞 시도는 지금 시도가 아니다. 앞 시도의 평가는
    // 저장·차감하지 않고 지금 시도의 평가만 저장한다(교차 리뷰 #2).
    @Test
    void 같은_제출본을_다시_냈어도_앞_시도의_평가는_저장하지_않고_지금_시도의_평가를_저장한다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft stale = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        stateTestSupport.expire(interviewId, REVIEW_STEP);
        ReviewDraft current = reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(stale, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloadComments(interviewId)).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
        reviewService.saveEvaluation(current, CodeReviewEvaluationFixture.review());
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(reloadComments(interviewId)).allMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(readTokenCount(member)).isZero()
        );
    }

    // 진행 락과 평가 상태가 TTL로 풀린 뒤 다시 낸 리뷰가 앞 평가의 커밋 직전에 리뷰를 읽으면, 평가가 끝난 코멘트를 지우고 평가 전
    // 코멘트로 바꾼다(교차 리뷰 #3). 다시 낸 리뷰의 준비가 code_review_interview 행을 잠가 읽으므로, 앞 평가가 커밋할 때까지 기다렸다가
    // 평가가 끝난 리뷰를 보고 409로 끝난다. 앞 평가는 두 번의 시도 확인을 마친 뒤 토큰 차감 직전(flush 뒤)에 세운다. 이때 앞 평가는
    // 자기 쓰기로도 그 행을 쥐고 있어, 이 테스트는 준비 쪽 잠금을 고정한다. 저장 쪽 잠금은 아래 테스트가 고정한다.
    @Test
    void 평가_저장이_커밋되기_전에_다시_낸_리뷰는_커밋을_기다리고_평가가_끝난_리뷰를_바꾸지_않는다() throws Exception {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        Pause pause = raceTestSupport.pauseTokenCharge(member.getId());
        CountDownLatch resubmissionRead = raceTestSupport.signalStateRead(interviewId, REVIEW_STEP);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService resubmitter = CodeReviewRaceTestSupport.newResubmissionExecutor();

        try {
            // when
            Future<?> evaluation = worker.submit(
                    () -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()));
            assertThat(pause.awaitPaused()).isTrue();
            stateTestSupport.expire(interviewId, REVIEW_STEP);
            Future<ReviewDraft> resubmission = resubmitter.submit(
                    () -> reviewService.prepare(interviewId, member.getId(), RESUBMISSION));
            raceTestSupport.awaitReadOrRowLockWait(resubmissionRead);
            pause.release();

            // then
            evaluation.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> resubmission.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS))
                    .hasCauseInstanceOf(ConflictException.class)
                    .hasRootCauseMessage("이미 리뷰를 제출했어요.");
        } finally {
            pause.release();
            worker.shutdown();
            resubmitter.shutdown();
        }
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(reloaded.getReviewSummary()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(reloadComments(interviewId)).hasSize(5).allMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(reloaded)).hasSize(3),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded))
                        .hasSize(1),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 이미_평가한_리뷰에는_다시_저장하지_않는다() {
        // given
        Member member = saveMember(2);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review());

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(readTokenCount(member)).isEqualTo(1);
    }

    // 평가 저장도 처음부터 면접 행을 잠근다. 잠그지 않으면 행을 처음 잠그는 것이 외래 키 확인의 공유 잠금이고, 그 뒤 단계 UPDATE가 배타
    // 잠금으로 올려야 해 그 행을 기다리는 다시 낸 리뷰와 서로 기다릴 수 있다. 앞 평가를 행 잠금 직후(첫 시도 확인 전, 아무것도 쓰기 전)에
    // 세우면 다시 낸 리뷰는 그 잠금을 기다리고, 앞 평가가 커밋한 뒤 평가가 끝난 리뷰를 보고 409다(교차 리뷰 #3).
    @Test
    void 평가_저장은_처음부터_면접_행을_잠가_다시_낸_리뷰가_기다린다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        Pause pause = raceTestSupport.pauseFirstStateRead(interviewId, REVIEW_STEP);
        ExecutorService worker = CodeReviewRaceTestSupport.newWorkerExecutor();
        ExecutorService resubmitter = CodeReviewRaceTestSupport.newResubmissionExecutor();

        try {
            // when
            Future<?> evaluation = worker.submit(
                    () -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()));
            assertThat(pause.awaitPaused()).isTrue();
            Future<ReviewDraft> resubmission = resubmitter.submit(
                    () -> reviewService.prepare(interviewId, member.getId(), RESUBMISSION));
            raceTestSupport.awaitDoneOrRowLockWait(resubmission);

            // then
            assertThat(resubmission.isDone()).isFalse();
            pause.release();
            evaluation.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> resubmission.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS))
                    .hasCauseInstanceOf(ConflictException.class)
                    .hasRootCauseMessage("이미 리뷰를 제출했어요.");
        } finally {
            pause.release();
            worker.shutdown();
            resubmitter.shutdown();
        }
        assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP);
    }

    // 지금 시도인지는 행 잠금 직후와 차감 직전에 두 번 본다. 그 사이 평가 상태가 TTL로 사라졌으면(폴링은 이미 실패로 보여 다시 내게 했다)
    // 차감 직전 확인에서 낡은 시도로 보고 저장·차감하지 않는다(교차 리뷰 #2 "저장 직전에 다시 확인").
    @Test
    void 평가를_저장하는_사이_평가_상태가_사라지면_차감_직전_확인에서_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        raceTestSupport.beforeStateRead(interviewId, REVIEW_STEP, 2,
                () -> stateTestSupport.expire(interviewId, REVIEW_STEP));

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        CodeReviewInterview reloaded = reloadInterview(interviewId);
        assertAll(
                () -> assertThat(reloaded.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(reloadComments(interviewId)).noneMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(reloaded)).isEmpty(),
                () -> assertThat(questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(reloaded))
                        .isEmpty(),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 리뷰를_내지_않았으면_결과_조회는_409다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();

        // when & then
        assertThatThrownBy(() -> reviewService.findReviewResult(interviewId, member.getId()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("아직 리뷰를 제출하지 않았어요.");
    }

    @Test
    void 평가_전이면_평가_중은_LLM_PENDING이고_실패했거나_기록이_없으면_LLM_FAILED다() {
        // given
        Member member = saveMember(1);
        Long pendingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(pendingId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long justCompletedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markCompleted(justCompletedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long failedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long expiredId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThat(proceedState(pendingId, member)).isEqualTo(InterviewProceedState.LLM_PENDING),
                () -> assertThat(proceedState(justCompletedId, member)).isEqualTo(InterviewProceedState.LLM_PENDING),
                () -> assertThat(proceedState(failedId, member)).isEqualTo(InterviewProceedState.LLM_FAILED),
                () -> assertThat(proceedState(expiredId, member)).isEqualTo(InterviewProceedState.LLM_FAILED)
        );
    }

    // 결과는 리뷰를 처리한 때의 값이라, 면접이 끝난 뒤에 다시 물어도 IN_PROGRESS와 1번 질문이다(목의 F와 같다).
    @Test
    void 평가가_끝났으면_Redis와_상관없이_리뷰_등급과_1번_질문을_준다() {
        // given
        Member member = saveMember(1);
        Long evaluatedId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(evaluatedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when
        CodeReviewStepResultResponse evaluated = reviewService.findReviewResult(evaluatedId, member.getId());
        CodeReviewStepResultResponse finished = reviewService.findReviewResult(finishedId, member.getId());

        // then
        for (CodeReviewStepResultResponse result : List.of(evaluated, finished)) {
            assertThat(result).isEqualTo(new CodeReviewStepCompletedResponse(InterviewProceedState.COMPLETED,
                    InterviewState.IN_PROGRESS, CodeReviewStage.FOLLOW_UP, AnswerRank.B, 1,
                    CodeReviewInterviewTestSupport.QUESTIONS.get(0)));
        }
    }

    @Test
    void 평가_전_리뷰의_상태를_읽지_못하면_결과_조회는_503이다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getBucket(
                CodeReviewProceedStateStore.createKey(interviewId, CodeReviewProceedStateStore.REVIEW_STEP),
                StringCodec.INSTANCE);

        // when & then
        assertThatThrownBy(() -> reviewService.findReviewResult(interviewId, member.getId()))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    private InterviewProceedState proceedState(Long interviewId, Member member) {
        return reviewService.findReviewResult(interviewId, member.getId()).proceedState();
    }

    // 앞 시도의 평가 상태가 TTL로 사라진 뒤 다시 내고, 앞 시도의 LLM_PENDING을 되살린다. Redis 장애 조치로 새 시도의 기록을 잃은 경우다.
    private void resubmitAndKeepOldAttemptCurrent(ReviewDraft draft, Member member, CodeReviewSubmission resubmission) {
        stateTestSupport.expire(draft.interviewId(), REVIEW_STEP);
        reviewService.prepare(draft.interviewId(), member.getId(), resubmission);
        stateTestSupport.markPending(draft.interviewId(), REVIEW_STEP, draft.attemptId());
    }

    private long countCommentDeletes(Runnable action) {
        long before = performanceSchemaProbe.countStatements(COMMENT_DELETE_DIGEST);
        action.run();
        return performanceSchemaProbe.countStatements(COMMENT_DELETE_DIGEST) - before;
    }

    /**
     * 이 면접의 준비 트랜잭션이 평가 상태를 처음 건드릴 때 커밋 직후 할 일을 건다. 커밋 직후 다른 스레드(새 트랜잭션)에서 면접 조회의
     * 총평과 평가 상태, 리뷰 결과 폴링의 상태를 읽는다. 준비가 평가 상태를 건드리지 않으면 아무것도 읽지 않는다(null).
     */
    private AtomicReference<List<String>> probeRightAfterCommit(Long interviewId, Member member) {
        AtomicReference<List<String>> seen = new AtomicReference<>();
        Thread submitter = Thread.currentThread();
        AtomicBoolean registered = new AtomicBoolean();
        willAnswer(invocation -> {
            if (Thread.currentThread() == submitter && TransactionSynchronizationManager.isSynchronizationActive()
                    && registered.compareAndSet(false, true)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        seen.set(callInAnotherThread(() -> {
                            CodeReviewInterviewResponse interview =
                                    codeReviewInterviewService.findInterview(interviewId, member.getId());
                            return List.of(interview.review().summary(), interview.curAnswerProceedState(),
                                    proceedState(interviewId, member).name());
                        }));
                    }
                });
            }
            return invocation.callRealMethod();
        }).given(redissonClient).getBucket(CodeReviewProceedStateStore.createKey(interviewId, REVIEW_STEP),
                StringCodec.INSTANCE);
        return seen;
    }

    private static <T> T callInAnotherThread(Callable<T> task) {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            return executor.submit(task).get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            executor.shutdown();
        }
    }

    private CodeReviewInterview reloadInterview(Long interviewId) {
        return codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow();
    }

    private List<CodeReviewComment> reloadComments(Long interviewId) {
        return commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(reloadInterview(interviewId));
    }

    // 면접 조회가 주는 순서(시작 줄, 그다음 번호)로 다시 내면 서버가 그 순서로 1부터 번호를 다시 붙인다.
    private static List<Comment> renumberByStartLine(List<Comment> comments) {
        List<Comment> sorted = comments.stream()
                .sorted(Comparator.comparingInt(Comment::startLine).thenComparingInt(Comment::commentNo))
                .toList();
        return IntStream.range(0, sorted.size())
                .mapToObj(index -> new Comment(index + 1, sorted.get(index).startLine(), sorted.get(index).endLine(),
                        sorted.get(index).body()))
                .toList();
    }

    private Member saveMember(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private void setTokenCount(Member member, int freeTokenCount) {
        tokenRepository.deleteAll(tokenRepository.findAll().stream()
                .filter(token -> token.getMemberId().equals(member.getId()))
                .toList());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
    }

    private int readTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount()
                + tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow().getTokenCount();
    }
}
