package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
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
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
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
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;

class CodeReviewReviewServiceTest extends BaseTest {

    private static final CodeReviewSubmission SUBMISSION = new CodeReviewSubmission(
            CodeReviewInterviewTestSupport.REVIEW_COMMENTS, CodeReviewInterviewTestSupport.REVIEW_SUMMARY);

    @Autowired
    private CodeReviewReviewService reviewService;
    @Autowired
    private CodeReviewProceedStateStore stateStore;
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
        stateStore.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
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
        stateStore.markPending(pendingId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long justCompletedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateStore.markCompleted(justCompletedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long evaluatedId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when & then
        for (Long interviewId : List.of(pendingId, justCompletedId, evaluatedId, finishedId)) {
            assertThatThrownBy(() -> reviewService.precheck(interviewId, member.getId()))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("이미 리뷰를 제출했어요.");
        }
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
        stateStore.markFailed(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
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

    // 진행 락이 TTL로 풀린 사이에 다른 리뷰를 다시 냈으면, 앞 평가는 지금 제출본과 맞지 않으므로 저장하지 않는다.
    @Test
    void 평가한_제출본과_저장된_제출본의_코멘트가_다르면_저장하지_않는다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        reviewService.prepare(interviewId, member.getId(), new CodeReviewSubmission(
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
        reviewService.prepare(interviewId, member.getId(), new CodeReviewSubmission(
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
        reviewService.prepare(interviewId, member.getId(), new CodeReviewSubmission(
                CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "다시 낸 총평"));

        // when & then
        assertThatThrownBy(() -> reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review()))
                .isInstanceOf(CodeReviewStaleEvaluationException.class);
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    // 글과 순서가 그대로인 제출본이면 앞 평가가 그 제출본의 평가이므로 저장한다.
    @Test
    void 같은_제출본을_같은_순서로_다시_냈으면_앞_평가를_저장한다() {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        ReviewDraft draft = reviewService.prepare(interviewId, member.getId(), SUBMISSION);
        reviewService.prepare(interviewId, member.getId(), SUBMISSION);

        // when
        reviewService.saveEvaluation(draft, CodeReviewEvaluationFixture.review());

        // then
        assertAll(
                () -> assertThat(reloadInterview(interviewId).getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(reloadComments(interviewId)).allMatch(CodeReviewComment::isEvaluated),
                () -> assertThat(readTokenCount(member)).isZero()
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
        stateStore.markPending(pendingId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long justCompletedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateStore.markCompleted(justCompletedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long failedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateStore.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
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
        stateStore.markFailed(evaluatedId, CodeReviewProceedStateStore.REVIEW_STEP);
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
