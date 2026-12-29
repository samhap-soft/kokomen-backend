package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.willThrow;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.InterviewType;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewProblemRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewCommentResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewStartResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewQuestionAndAnswerResponse;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;

class CodeReviewInterviewServiceTest extends BaseTest {

    @Autowired
    private CodeReviewInterviewService codeReviewInterviewService;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewProblemTestSupport problemTestSupport;
    @Autowired
    private CodeReviewProblemRepository problemRepository;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;

    // 면접 id가 질문 순번과, 질문 PK가 순번과 우연히 같아지지 않게 다른 회원의 기록을 먼저 둔다.
    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 시작하면_ACTIVE_BASIC_문제로_리뷰_단계의_면접을_만들고_토큰은_차감하지_않는다() {
        // given
        Member member = saveMemberWithTokens(4);
        CodeReviewProblem problem = problemTestSupport.saveProblem();
        problemTestSupport.saveProblem(
                CodeReviewProblemFixtureBuilder.builder().state(CodeReviewProblemState.INACTIVE));

        // when
        CodeReviewInterviewStartResponse response = codeReviewInterviewService.start(member.getId());

        // then
        Interview interview = interviewRepository.findById(response.interviewId()).orElseThrow();
        CodeReviewInterview codeReviewInterview =
                codeReviewInterviewRepository.findByInterviewId(response.interviewId()).orElseThrow();
        assertAll(
                () -> assertThat(interview.getInterviewType()).isEqualTo(InterviewType.CODE_REVIEW),
                () -> assertThat(interview.getMaxQuestionCount()).isEqualTo(4),
                () -> assertThat(interview.getMember().getId()).isEqualTo(member.getId()),
                () -> assertThat(codeReviewInterview.getProblem().getId()).isEqualTo(problem.getId()),
                () -> assertThat(codeReviewInterview.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(codeReviewInterview.isReviewSubmitted()).isFalse(),
                () -> assertThat(readTokenCount(member)).isEqualTo(4)
        );
    }

    @Test
    void 토큰이_4개보다_적으면_문제가_없어도_토큰_오류를_먼저_준다() {
        // given
        Member member = saveMemberWithTokens(3);
        long interviewCount = interviewRepository.count();

        // when & then
        assertThatThrownBy(() -> codeReviewInterviewService.start(member.getId()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
        assertThat(interviewRepository.count()).isEqualTo(interviewCount);
    }

    // 기획안 5.1: 등록된 문제가 없으면 500이 아니라 400과 안내 문구다.
    @Test
    void 출제할_ACTIVE_BASIC_문제가_없으면_400이고_면접을_만들지_않는다() {
        // given
        Member member = saveMemberWithTokens(4);
        problemTestSupport.saveProblem(
                CodeReviewProblemFixtureBuilder.builder().state(CodeReviewProblemState.INACTIVE));
        long interviewCount = interviewRepository.count();

        // when & then
        assertThatThrownBy(() -> codeReviewInterviewService.start(member.getId()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("지금은 출제할 코드 리뷰 문제가 없어요. 잠시 후 다시 시도해 주세요.");
        assertThat(interviewRepository.count()).isEqualTo(interviewCount);
    }

    // 핵심 포인트가 1개뿐인 문제는 시드 오류다. 끝까지 채점할 수 없으니 같은 안내로 내지 않는다.
    @Test
    void 핵심_포인트가_어긋난_문제로는_시작하지_않는다() {
        // given
        Member member = saveMemberWithTokens(4);
        CodeReviewProblem problem = problemRepository.save(CodeReviewProblemFixtureBuilder.builder()
                .code("BROKEN_PROBLEM").build());
        problemTestSupport.saveCorePoints(problem, List.of(new CodeReviewSeedProblem.CorePoint(1,
                CodeReviewCorePointKind.BUG, 23, 23, "하나뿐인 핵심 포인트")));
        long interviewCount = interviewRepository.count();

        // when & then
        assertThatThrownBy(() -> codeReviewInterviewService.start(member.getId()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("지금은 출제할 코드 리뷰 문제가 없어요. 잠시 후 다시 시도해 주세요.");
        assertThat(interviewRepository.count()).isEqualTo(interviewCount);
    }

    @Test
    void 리뷰를_내기_전에는_리뷰와_현재_질문이_없고_상태는_NONE이다() {
        // given
        Member member = saveMember();
        CodeReviewInterview codeReviewInterview = interviewTestSupport.saveInterview(member);
        Long interviewId = codeReviewInterview.getInterview().getId();

        // when
        CodeReviewInterviewResponse response = codeReviewInterviewService.findInterview(interviewId, member.getId());

        // then
        assertAll(
                () -> assertThat(response.interviewId()).isEqualTo(interviewId),
                () -> assertThat(response.interviewType()).isEqualTo(InterviewType.CODE_REVIEW),
                () -> assertThat(response.interviewState()).isEqualTo(InterviewState.IN_PROGRESS),
                () -> assertThat(response.stage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(response.problem().title()).isEqualTo(CodeReviewSeedProblem.TITLE),
                () -> assertThat(response.problem().code()).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE),
                () -> assertThat(response.review()).isNull(),
                () -> assertThat(response.curQuestionId()).isNull(),
                () -> assertThat(response.curQuestion()).isNull(),
                () -> assertThat(response.prevQuestionsAndAnswers()).isEmpty(),
                () -> assertThat(response.curQuestionCount()).isZero(),
                () -> assertThat(response.maxQuestionCount()).isEqualTo(4),
                () -> assertThat(response.curAnswerProceedState()).isEqualTo("NONE")
        );
    }

    // 리뷰 제출본은 평가 전에 저장한다. 평가 중에 새로고침해도 같은 리뷰를 보여 주고 폴링을 이어 간다.
    @Test
    void 평가_중인_리뷰는_제출본을_시작_줄_순으로_주고_상태는_LLM_PENDING이다() {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        // when
        CodeReviewInterviewResponse response = codeReviewInterviewService.findInterview(interviewId, member.getId());

        // then
        assertAll(
                () -> assertThat(response.stage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(response.review().summary()).isEqualTo(CodeReviewInterviewTestSupport.REVIEW_SUMMARY),
                () -> assertThat(response.review().comments())
                        .extracting(CodeReviewCommentResponse::commentId, CodeReviewCommentResponse::startLine,
                                CodeReviewCommentResponse::endLine)
                        .containsExactly(tuple(2, 23, 23), tuple(3, 28, 28), tuple(4, 37, 37), tuple(1, 41, 45),
                                tuple(5, 49, 53)),
                () -> assertThat(response.curQuestionId()).isNull(),
                () -> assertThat(response.curQuestionCount()).isEqualTo(1),
                () -> assertThat(response.curAnswerProceedState()).isEqualTo("LLM_PENDING")
        );
    }

    // 워커는 평가를 커밋한 뒤 COMPLETED를 쓴다. DB를 읽은 뒤 Redis를 읽기 전에 끝나면 평가 없이 COMPLETED가 보이고, 이때는 평가 중이다.
    @Test
    void 리뷰_평가를_저장하기_전에_보인_COMPLETED는_LLM_PENDING이다() {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markCompleted(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        // when & then
        assertThat(codeReviewInterviewService.findInterview(interviewId, member.getId()).curAnswerProceedState())
                .isEqualTo("LLM_PENDING");
    }

    // 실패 기록이 TTL로 사라져도 제출본이 남아 있으면 평가에 실패한 것이다. 프론트는 그 제출본으로 다시 낸다.
    @Test
    void 평가에_실패했거나_기록이_사라진_리뷰는_LLM_FAILED이고_질문_수에_리뷰가_들어간다() {
        // given
        Member member = saveMember();
        Long failedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long expiredId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();

        // when
        CodeReviewInterviewResponse failed = codeReviewInterviewService.findInterview(failedId, member.getId());
        CodeReviewInterviewResponse expired = codeReviewInterviewService.findInterview(expiredId, member.getId());

        // then
        assertAll(
                () -> assertThat(failed.curAnswerProceedState()).isEqualTo("LLM_FAILED"),
                () -> assertThat(failed.curQuestionCount()).isEqualTo(1),
                () -> assertThat(failed.review().comments()).hasSize(5),
                () -> assertThat(expired.curAnswerProceedState()).isEqualTo("LLM_FAILED")
        );
    }

    @Test
    void 꼬리질문_단계는_답이_없는_마지막_질문과_그_답변_상태를_준다() {
        // given
        Member member = saveMember();
        Long noneId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        Long pendingId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markPending(pendingId, 2);
        Long failedId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(failedId, 2);

        // when
        CodeReviewInterviewResponse none = codeReviewInterviewService.findInterview(noneId, member.getId());
        CodeReviewInterviewResponse pending = codeReviewInterviewService.findInterview(pendingId, member.getId());
        CodeReviewInterviewResponse failed = codeReviewInterviewService.findInterview(failedId, member.getId());

        // then
        assertAll(
                () -> assertThat(none.stage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(none.curQuestionId()).isEqualTo(1),
                () -> assertThat(none.curQuestion()).isEqualTo(CodeReviewInterviewTestSupport.QUESTIONS.get(0)),
                () -> assertThat(none.curAnswerProceedState()).isEqualTo("NONE"),
                () -> assertThat(none.curQuestionCount()).isEqualTo(1),
                () -> assertThat(none.review().comments()).hasSize(5),
                () -> assertThat(pending.curQuestionId()).isEqualTo(2),
                () -> assertThat(pending.curAnswerProceedState()).isEqualTo("LLM_PENDING"),
                () -> assertThat(pending.curQuestionCount()).isEqualTo(3),
                () -> assertThat(pending.prevQuestionsAndAnswers())
                        .extracting(CodeReviewQuestionAndAnswerResponse::questionId,
                                CodeReviewQuestionAndAnswerResponse::question,
                                CodeReviewQuestionAndAnswerResponse::answer)
                        .containsExactly(tuple(1, CodeReviewInterviewTestSupport.QUESTIONS.get(0),
                                CodeReviewInterviewTestSupport.ANSWERS.get(0))),
                () -> assertThat(failed.curAnswerProceedState()).isEqualTo("LLM_FAILED"),
                () -> assertThat(failed.curQuestionCount()).isEqualTo(3)
        );
    }

    @Test
    void 끝난_면접은_현재_질문과_상태가_없고_질문_수는_4다() {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 3);

        // when
        CodeReviewInterviewResponse response = codeReviewInterviewService.findInterview(interviewId, member.getId());

        // then
        assertAll(
                () -> assertThat(response.interviewState()).isEqualTo(InterviewState.FINISHED),
                () -> assertThat(response.stage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(response.curQuestionId()).isNull(),
                () -> assertThat(response.curQuestion()).isNull(),
                () -> assertThat(response.curAnswerProceedState()).isNull(),
                () -> assertThat(response.curQuestionCount()).isEqualTo(4),
                () -> assertThat(response.prevQuestionsAndAnswers())
                        .extracting(CodeReviewQuestionAndAnswerResponse::questionId).containsExactly(1, 2, 3)
        );
    }

    // 조회가 Redis 장애로 막히지 않게 상태만 기본값으로 둔다. 리뷰 제출본이 있으면 평가 중으로 보고(다시 내게 하지 않는다), 꼬리질문은
    // 기록이 없는 것으로 본다(시스템 설계와 같다).
    @Test
    void Redis를_읽지_못하면_리뷰는_LLM_PENDING이고_꼬리질문은_NONE이다() {
        // given
        Member member = saveMember();
        Long reviewingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient).getBucket(
                CodeReviewProceedStateStore.createKey(reviewingId, CodeReviewProceedStateStore.REVIEW_STEP),
                StringCodec.INSTANCE);
        willThrow(new IllegalStateException("Redis 연결이 끊겼어요.")).given(redissonClient)
                .getBucket(CodeReviewProceedStateStore.createKey(followUpId, 2), StringCodec.INSTANCE);

        // when
        CodeReviewInterviewResponse reviewing = codeReviewInterviewService.findInterview(reviewingId, member.getId());
        CodeReviewInterviewResponse followUp = codeReviewInterviewService.findInterview(followUpId, member.getId());

        // then
        assertAll(
                () -> assertThat(reviewing.curAnswerProceedState()).isEqualTo("LLM_PENDING"),
                () -> assertThat(reviewing.curQuestionCount()).isEqualTo(1),
                () -> assertThat(followUp.curAnswerProceedState()).isEqualTo("NONE"),
                () -> assertThat(followUp.curQuestionCount()).isEqualTo(2)
        );
    }

    @Test
    void 없는_면접과_코드_리뷰가_아닌_면접은_404이고_다른_회원의_면접은_403이다() {
        // given
        Member member = saveMember();
        Member otherMember = saveMember();
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        Interview systemDesign = interviewRepository.save(
                InterviewFixtureBuilder.systemDesign().member(member).build());

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> codeReviewInterviewService.findInterview(interviewId + 1000,
                        member.getId()))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage("면접을 찾을 수 없어요."),
                () -> assertThatThrownBy(() -> codeReviewInterviewService.findInterview(systemDesign.getId(),
                        member.getId()))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage("면접을 찾을 수 없어요."),
                () -> assertThatThrownBy(() -> codeReviewInterviewService.findInterview(interviewId,
                        otherMember.getId()))
                        .isInstanceOf(ForbiddenException.class)
                        .hasMessage("본인의 면접만 볼 수 있어요.")
        );
    }

    private Member saveMember() {
        return memberRepository.save(MemberFixtureBuilder.builder().build());
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        Member member = saveMember();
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
