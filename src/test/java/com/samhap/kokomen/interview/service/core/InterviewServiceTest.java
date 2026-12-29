package com.samhap.kokomen.interview.service.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.domain.AnswerMemoState;
import com.samhap.kokomen.answer.domain.AnswerMemoVisibility;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.answer.repository.AnswerLikeRepository;
import com.samhap.kokomen.answer.repository.AnswerMemoRepository;
import com.samhap.kokomen.answer.repository.AnswerRepository;
import com.samhap.kokomen.category.domain.Category;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.dto.ClientIp;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.fixture.answer.AnswerFixtureBuilder;
import com.samhap.kokomen.global.fixture.answer.AnswerLikeFixtureBuilder;
import com.samhap.kokomen.global.fixture.answer.AnswerMemoFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.InterviewLikeFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.QuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.RootQuestionFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.mysql.MySqlPerformanceSchemaProbe;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignAnswerFixtureBuilder;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignInterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignProblemTestSupport;
import com.samhap.kokomen.global.fixture.systemdesign.SystemDesignQuestionFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.InterviewType;
import com.samhap.kokomen.interview.domain.Question;
import com.samhap.kokomen.interview.domain.RootQuestion;
import com.samhap.kokomen.interview.domain.RootQuestionType;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignInterview;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignProblem;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignQuestion;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignStage;
import com.samhap.kokomen.interview.external.dto.response.InterviewSummaryResponses;
import com.samhap.kokomen.interview.repository.InterviewLikeRepository;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.QuestionRepository;
import com.samhap.kokomen.interview.repository.RootQuestionRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignAnswerRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignInterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignProblemQuestionRepository;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignQuestionRepository;
import com.samhap.kokomen.interview.service.dto.InterviewResultResponse;
import com.samhap.kokomen.interview.service.dto.InterviewSummaryResponse;
import com.samhap.kokomen.interview.service.dto.RootQuestionReferenceAnswer;
import com.samhap.kokomen.interview.service.social.InterviewViewCountService;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.redisson.client.codec.Codec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;

class InterviewServiceTest extends BaseTest {

    // MySQL이 정규화한 SQL(DIGEST_TEXT)에서 답변 메모 테이블을 읽은 문장
    private static final String ANSWER_MEMO_DIGEST = "%`answer_memo`%";

    @Autowired
    private InterviewService interviewService;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private AnswerRepository answerRepository;
    @Autowired
    private QuestionRepository questionRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private RootQuestionRepository rootQuestionRepository;
    @Autowired
    private InterviewLikeRepository interviewLikeRepository;
    @Autowired
    private AnswerLikeRepository answerLikeRepository;
    @Autowired
    private AnswerMemoRepository answerMemoRepository;
    @Autowired
    private SystemDesignInterviewRepository systemDesignInterviewRepository;
    @Autowired
    private SystemDesignQuestionRepository systemDesignQuestionRepository;
    @Autowired
    private SystemDesignAnswerRepository systemDesignAnswerRepository;
    @Autowired
    private SystemDesignProblemQuestionRepository systemDesignProblemQuestionRepository;
    @Autowired
    private SystemDesignProblemTestSupport systemDesignProblemTestSupport;
    @Autowired
    private CodeReviewInterviewTestSupport codeReviewInterviewTestSupport;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private MySqlPerformanceSchemaProbe performanceSchemaProbe;

    @Test
    void 좋아요를_누르지_않은_인터뷰에_대해_좋아요를_취소하면_예외가_발생한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).likeCount(1L).build());

        // when & then
        assertThatThrownBy(() -> interviewService.unlikeInterview(interview.getId(), new MemberAuth(member.getId())))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("좋아요를 누르지 않은 인터뷰입니다.");
    }

    @Test
    void 내_인터뷰_목록을_조회할_때_완료된_인터뷰의_경우에만_이미_좋아요를_눌렀는지_여부도_함께_조회된다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).likeCount(1L).build());
        Interview interview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.IN_PROGRESS).build());

        interviewLikeRepository.save(
                InterviewLikeFixtureBuilder.builder().interview(interview1).member(member).build());

        // when
        List<InterviewSummaryResponse> interviewSummaryResponses = interviewService.findMyInterviews(
                new MemberAuth(member.getId()), null,
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertAll(
                () -> assertThat(interviewSummaryResponses).hasSize(2),
                () -> assertThat(interviewSummaryResponses.get(0).interviewId()).isEqualTo(interview2.getId()),
                () -> assertThat(interviewSummaryResponses.get(0).interviewAlreadyLiked()).isNull(),
                () -> assertThat(interviewSummaryResponses.get(1).interviewId()).isEqualTo(interview1.getId()),
                () -> assertThat(interviewSummaryResponses.get(1).interviewAlreadyLiked()).isTrue()
        );
    }

    @Test
    void 남의_인터뷰_목록을_조회할_때_이미_좋아요를_눌렀는지_여부도_함께_조회된다() {
        // given
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member targetMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(targetMember).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).likeCount(1L)
                        .build());
        Interview interview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(targetMember).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).build());

        interviewLikeRepository.save(
                InterviewLikeFixtureBuilder.builder().interview(interview1).member(readerMember).build());

        // when
        List<InterviewSummaryResponse> interviewSummaryResponses = interviewService.findOtherMemberInterviews(
                targetMember.getId(),
                new MemberAuth(readerMember.getId()),
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"))
        ).interviewSummaries();

        // then
        assertAll(
                () -> assertThat(interviewSummaryResponses).hasSize(2),
                () -> assertThat(interviewSummaryResponses.get(0).interviewId()).isEqualTo(interview2.getId()),
                () -> assertThat(interviewSummaryResponses.get(0).interviewAlreadyLiked()).isFalse(),
                () -> assertThat(interviewSummaryResponses.get(1).interviewId()).isEqualTo(interview1.getId()),
                () -> assertThat(interviewSummaryResponses.get(1).interviewAlreadyLiked()).isTrue()
        );
    }

    @Test
    void 남의_인터뷰_결과를_조회할_때_답변과_인터뷰_각각에_대해_이미_좋아요를_눌렀는지_여부도_함께_조회된다() {
        // given
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member targetMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(targetMember).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());
        Question question2 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        Answer answer2 = answerRepository.save(AnswerFixtureBuilder.builder().question(question2).build());
        Question question3 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question3).build());

        interviewLikeRepository.save(
                InterviewLikeFixtureBuilder.builder().interview(interview).member(readerMember).build());
        answerLikeRepository.save(AnswerLikeFixtureBuilder.builder().member(readerMember).answer(answer1).build());
        answerLikeRepository.save(AnswerLikeFixtureBuilder.builder().member(readerMember).answer(answer2).build());

        // when
        InterviewResultResponse results = interviewService.findOtherMemberInterviewResult(interview.getId(),
                new MemberAuth(readerMember.getId()),
                new ClientIp("1.1.1.1"));

        // then
        assertAll(
                () -> assertThat(results.interviewAlreadyLiked()).isTrue(),
                () -> assertThat(results.feedbacks().get(0).answerAlreadyLiked()).isTrue(),
                () -> assertThat(results.feedbacks().get(1).answerAlreadyLiked()).isTrue(),
                () -> assertThat(results.feedbacks().get(2).answerAlreadyLiked()).isFalse()
        );
    }

    @MethodSource("providePageSizeAndInterviewCountAndTotalPageCount")
    @ParameterizedTest
    void 다른_사람의_인터뷰_목록을_조회할_때_전체_페이지_수를_계산해서_응답한다(int pageSize, long interviewCount, long totalPageCount) {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        for (int i = 0; i < interviewCount; i++) {
            interviewRepository.save(
                    InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                            .interviewState(InterviewState.FINISHED).build());
        }

        // when
        long actualTotalPageCount = interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(),
                PageRequest.of(0, pageSize, Sort.by(Direction.DESC, "id"))
        ).totalPageCount();

        // then
        assertThat(actualTotalPageCount).isEqualTo(totalPageCount);
    }

    private static Stream<Arguments> providePageSizeAndInterviewCountAndTotalPageCount() {
        return Stream.of(
                Arguments.of(10, 0, 0),
                Arguments.of(10, 1, 1),
                Arguments.of(10, 11, 2),
                Arguments.of(10, 20, 2),
                Arguments.of(10, 21, 3)
        );
    }

    @Test
    void 내_인터뷰_목록_조회시_완료된_인터뷰는_답변_메모_공개_여부와_상관_없이_작성된_답변_메모_개수를_응답한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).likeCount(1L).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());
        Question question2 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer2 = answerRepository.save(AnswerFixtureBuilder.builder().question(question2).build());

        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer1).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer2).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null,
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses.get(0).submittedAnswerMemoCount()).isEqualTo(2);
    }

    @Test
    void 내_인터뷰_목록_조회시_작성된_답변_메모_개수를_응답할_때_작성_중인_답변_메모는_세지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).likeCount(1L).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());
        Question question2 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer2 = answerRepository.save(AnswerFixtureBuilder.builder().question(question2).build());

        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer1).answerMemoState(AnswerMemoState.TEMP)
                        .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer2).answerMemoState(AnswerMemoState.TEMP)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null,
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses.get(0).submittedAnswerMemoCount()).isZero();
    }

    @MethodSource("provideAnswerMemoStateAndHasTempAnswerMemo")
    @ParameterizedTest
    void 내_인터뷰_목록_조회시_완료된_인터뷰는_작성중인_답변_메모가_존재하는지_응답한다(AnswerMemoState answerMemoState, boolean hasTempAnswerMemo) {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.FINISHED).likeCount(1L).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());

        answerMemoRepository.save(AnswerMemoFixtureBuilder.builder().answer(answer1).answerMemoState(answerMemoState)
                .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null,
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses.get(0).hasTempAnswerMemo()).isEqualTo(hasTempAnswerMemo);
    }

    private static Stream<Arguments> provideAnswerMemoStateAndHasTempAnswerMemo() {
        return Stream.of(
                Arguments.of(AnswerMemoState.TEMP, true),
                Arguments.of(AnswerMemoState.SUBMITTED, false)
        );
    }

    @Test
    void 내_인터뷰_목록_조회시_완료되지_않은_인터뷰는_작성된_답변_메모_개수와_작성중인_답변_메모가_존재하는지_여부를_응답하지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion)
                        .interviewState(InterviewState.IN_PROGRESS).likeCount(1L).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null,
                PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertAll(
                () -> assertThat(responses.get(0).submittedAnswerMemoCount()).isNull(),
                () -> assertThat(responses.get(0).hasTempAnswerMemo()).isNull()
        );
    }

    @Test
    void 다른_사람_인터뷰_목록_조회시_작성이_완료된_공개_답변_메모_개수만_응답한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).maxQuestionCount(4)
                        .interviewState(InterviewState.FINISHED)
                        .likeCount(1L).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());
        Question question2 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer2 = answerRepository.save(AnswerFixtureBuilder.builder().question(question2).build());
        Question question3 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer3 = answerRepository.save(AnswerFixtureBuilder.builder().question(question3).build());
        Question question4 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer4 = answerRepository.save(AnswerFixtureBuilder.builder().question(question4).build());

        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer1).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer2).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer3).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer4).answerMemoState(AnswerMemoState.TEMP)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());

        interviewLikeRepository.save(
                InterviewLikeFixtureBuilder.builder().interview(interview1).member(member).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"))
        ).interviewSummaries();

        // then
        assertAll(
                () -> assertThat(responses.get(0).submittedAnswerMemoCount()).isEqualTo(2),
                () -> assertThat(responses.get(0).hasTempAnswerMemo()).isNull()
        );
    }

    @Test
    void 다른_사람_인터뷰_목록_조회시_작성중인_답변_존재_여부는_응답하지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview interview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).maxQuestionCount(4)
                        .interviewState(InterviewState.FINISHED)
                        .likeCount(1L).build());
        Question question1 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer1 = answerRepository.save(AnswerFixtureBuilder.builder().question(question1).build());
        Question question2 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer2 = answerRepository.save(AnswerFixtureBuilder.builder().question(question2).build());
        Question question3 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer3 = answerRepository.save(AnswerFixtureBuilder.builder().question(question3).build());
        Question question4 = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview1).build());
        Answer answer4 = answerRepository.save(AnswerFixtureBuilder.builder().question(question4).build());

        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer1).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer2).answerMemoState(AnswerMemoState.TEMP)
                        .answerMemoVisibility(AnswerMemoVisibility.PRIVATE).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer3).answerMemoState(AnswerMemoState.SUBMITTED)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());
        answerMemoRepository.save(
                AnswerMemoFixtureBuilder.builder().answer(answer4).answerMemoState(AnswerMemoState.TEMP)
                        .answerMemoVisibility(AnswerMemoVisibility.PUBLIC).build());

        interviewLikeRepository.save(
                InterviewLikeFixtureBuilder.builder().interview(interview1).member(member).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"))
        ).interviewSummaries();
        // then
        assertThat(responses.get(0).hasTempAnswerMemo()).isNull();
    }

    @Test
    void 자신의_인터뷰_결과_조회시_참조_답변이_포함된다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(101).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        // 다른 사용자들의 참조 답변 데이터
        Member otherMember1 = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember1).rootQuestion(rootQuestion).likeCount(10L)
                        .build());
        Question otherQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview1).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion1).content("우수한 답변 1").answerRank(AnswerRank.A)
                        .build());

        Member otherMember2 = memberRepository.save(MemberFixtureBuilder.builder().nickname("이영희").build());
        Interview otherInterview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember2).rootQuestion(rootQuestion).likeCount(5L)
                        .build());
        Question otherQuestion2 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview2).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion2).content("우수한 답변 2").answerRank(AnswerRank.A)
                        .build());

        Member otherMember3 = memberRepository.save(MemberFixtureBuilder.builder().nickname("박민수").build());
        Interview otherInterview3 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember3).rootQuestion(rootQuestion).likeCount(3L)
                        .build());
        Question otherQuestion3 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview3).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion3).content("괜찮은 답변").answerRank(AnswerRank.B)
                        .build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers()).hasSize(3);

        List<RootQuestionReferenceAnswer> referenceAnswers = result.rootQuestionReferenceAnswers();

        // A 랭크가 먼저, 인터뷰 좋아요 수 높은 순으로 정렬
        assertAll(
                () -> assertThat(referenceAnswers.get(0).nickname()).isEqualTo("김철수"),
                () -> assertThat(referenceAnswers.get(0).answerContent()).isEqualTo("우수한 답변 1"),
                () -> assertThat(referenceAnswers.get(0).answerRank()).isEqualTo(AnswerRank.A),
                () -> assertThat(referenceAnswers.get(1).nickname()).isEqualTo("이영희"),
                () -> assertThat(referenceAnswers.get(1).answerContent()).isEqualTo("우수한 답변 2"),
                () -> assertThat(referenceAnswers.get(1).answerRank()).isEqualTo(AnswerRank.A),
                () -> assertThat(referenceAnswers.get(2).nickname()).isEqualTo("박민수"),
                () -> assertThat(referenceAnswers.get(2).answerContent()).isEqualTo("괜찮은 답변"),
                () -> assertThat(referenceAnswers.get(2).answerRank()).isEqualTo(AnswerRank.B)
        );
    }

    @Test
    void 라이브_코테_인터뷰_결과_조회시_참조_답변은_노출되지_않는다() {
        // given
        RootQuestion codingRootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().category(Category.ALGORITHM_DATA_STRUCTURE)
                        .questionType(RootQuestionType.CODE).title("Two Sum").content("두 수의 합").build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(codingRootQuestion)
                        .interviewType(InterviewType.LIVE_CODING).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        // 같은 코딩 문제에 대한 다른 사용자의 A랭크 답변(참조 답변 후보)
        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember).rootQuestion(codingRootQuestion)
                        .interviewType(InterviewType.LIVE_CODING).likeCount(10L).build());
        Question otherQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion).content("우수한 코드").answerRank(AnswerRank.A)
                        .build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers()).isEmpty();
    }

    @Test
    void A랭크_답변이_3개_미만일_때_B랭크로_채운다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(102).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        // A 랭크 답변 1개만
        Member otherMember1 = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember1).rootQuestion(rootQuestion).likeCount(10L)
                        .build());
        Question otherQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview1).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion1).content("A 랭크 답변").answerRank(AnswerRank.A)
                        .build());

        // B 랭크 답변 2개
        Member otherMember2 = memberRepository.save(MemberFixtureBuilder.builder().nickname("이영희").build());
        Interview otherInterview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember2).rootQuestion(rootQuestion).likeCount(8L)
                        .build());
        Question otherQuestion2 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview2).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion2).content("B 랭크 답변 1").answerRank(AnswerRank.B)
                        .build());

        Member otherMember3 = memberRepository.save(MemberFixtureBuilder.builder().nickname("박민수").build());
        Interview otherInterview3 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember3).rootQuestion(rootQuestion).likeCount(5L)
                        .build());
        Question otherQuestion3 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview3).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion3).content("B 랭크 답변 2").answerRank(AnswerRank.B)
                        .build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers()).hasSize(3);

        List<RootQuestionReferenceAnswer> referenceAnswers = result.rootQuestionReferenceAnswers();

        // A 랭크 1개 + B 랭크 2개 (인터뷰 좋아요 수 높은 순)
        assertAll(
                () -> assertThat(referenceAnswers.get(0).answerRank()).isEqualTo(AnswerRank.A),
                () -> assertThat(referenceAnswers.get(0).answerContent()).isEqualTo("A 랭크 답변"),
                () -> assertThat(referenceAnswers.get(1).answerRank()).isEqualTo(AnswerRank.B),
                () -> assertThat(referenceAnswers.get(1).answerContent()).isEqualTo("B 랭크 답변 1"),
                () -> assertThat(referenceAnswers.get(2).answerRank()).isEqualTo(AnswerRank.B),
                () -> assertThat(referenceAnswers.get(2).answerContent()).isEqualTo("B 랭크 답변 2")
        );
    }

    @Test
    void 자신의_인터뷰는_참조_답변에서_제외된다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(103).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).likeCount(100L)
                        .build()); // 가장 높은 좋아요
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(question).content("내 답변").answerRank(AnswerRank.A).build());

        // 다른 사용자 답변
        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember).rootQuestion(rootQuestion).likeCount(10L)
                        .build());
        Question otherQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion).content("다른 사용자 답변").answerRank(AnswerRank.A)
                        .build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers()).hasSize(1);
        assertThat(result.rootQuestionReferenceAnswers().get(0).answerContent()).isEqualTo("다른 사용자 답변");
        assertThat(result.rootQuestionReferenceAnswers().get(0).nickname()).isEqualTo("김철수");
    }

    @Test
    void A와_B랭크_답변이_없으면_빈_리스트를_반환한다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(104).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        // C, D, F 랭크 답변들만 존재
        Member otherMember1 = memberRepository.save(
                MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember1).rootQuestion(rootQuestion).likeCount(10L)
                        .build());
        Question otherQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview1).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion1).content("C 랭크 답변").answerRank(AnswerRank.C)
                        .build());

        Member otherMember2 = memberRepository.save(
                MemberFixtureBuilder.builder().nickname("이영희").build());
        Interview otherInterview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember2).rootQuestion(rootQuestion).likeCount(5L)
                        .build());
        Question otherQuestion2 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview2).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion2).content("D 랭크 답변").answerRank(AnswerRank.D)
                        .build());

        Member otherMember3 = memberRepository.save(
                MemberFixtureBuilder.builder().nickname("박민수").build());
        Interview otherInterview3 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember3).rootQuestion(rootQuestion).likeCount(3L)
                        .build());
        Question otherQuestion3 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview3).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion3).content("F 랭크 답변").answerRank(AnswerRank.F)
                        .build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then - A, B 랭크가 없으므로 빈 리스트 반환
        assertThat(result.rootQuestionReferenceAnswers()).isEmpty();
    }

    @Test
    void 비회원_면접의_답변은_참조_답변에서_제외된다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(105).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember).rootQuestion(rootQuestion).build());
        Question otherQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion).content("회원 답변").answerRank(AnswerRank.A)
                        .build());

        // 같은 루트 질문에 대한 비회원 면접의 A, B 랭크 답변
        Interview guestInterview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(null).guestIp("11.22.33.44").rootQuestion(rootQuestion)
                        .build());
        Question guestQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(guestInterview1).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(guestQuestion1).content("비회원 A 랭크 답변")
                        .answerRank(AnswerRank.A).build());

        Interview guestInterview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(null).guestIp("55.66.77.88").rootQuestion(rootQuestion)
                        .build());
        Question guestQuestion2 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(guestInterview2).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(guestQuestion2).content("비회원 B 랭크 답변")
                        .answerRank(AnswerRank.B).build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers())
                .extracting(RootQuestionReferenceAnswer::answerContent)
                .containsExactly("회원 답변");
    }

    @Test
    void 비회원이_인터뷰_결과를_조회할_때도_비회원_면접의_답변은_참조_답변에서_제외된다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(106).build());
        Interview guestInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(null).guestIp("11.22.33.44").rootQuestion(rootQuestion)
                        .build());
        Question guestQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(guestInterview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(guestQuestion).build());

        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember).rootQuestion(rootQuestion).build());
        Question otherQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherQuestion).content("회원 답변").answerRank(AnswerRank.A)
                        .build());

        // 같은 루트 질문에 대한 다른 비회원 면접의 A 랭크 답변
        Interview otherGuestInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(null).guestIp("55.66.77.88").rootQuestion(rootQuestion)
                        .build());
        Question otherGuestQuestion = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherGuestInterview).build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherGuestQuestion).content("다른 비회원 답변")
                        .answerRank(AnswerRank.A).build());

        guestInterview.evaluate("총 피드백", 50);
        interviewRepository.save(guestInterview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(guestInterview.getId(),
                MemberAuth.notAuthenticated(), new ClientIp("11.22.33.44"));

        // then
        assertThat(result.rootQuestionReferenceAnswers())
                .extracting(RootQuestionReferenceAnswer::answerContent)
                .containsExactly("회원 답변");
    }

    @Test
    void 꼬리_질문의_답변은_참조_답변에서_제외된다() {
        // given
        RootQuestion rootQuestion = rootQuestionRepository.save(
                RootQuestionFixtureBuilder.builder().content("자바의 특징은?").questionOrder(107).build());
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        Question question = questionRepository.save(QuestionFixtureBuilder.builder().interview(interview).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(question).build());

        // 루트 질문 답변은 C 랭크, 꼬리 질문 답변은 A 랭크인 인터뷰
        Member otherMember1 = memberRepository.save(MemberFixtureBuilder.builder().nickname("김철수").build());
        Interview otherInterview1 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember1).rootQuestion(rootQuestion).likeCount(10L)
                        .build());
        Question otherFirstQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview1).content("자바의 특징은?").build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherFirstQuestion1).content("루트 질문 답변")
                        .answerRank(AnswerRank.C).build());
        Question otherFollowUpQuestion1 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview1).content("JVM은 어떻게 동작하나요?").build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherFollowUpQuestion1).content("꼬리 질문 답변")
                        .answerRank(AnswerRank.A).build());

        // 루트 질문 답변이 B 랭크인 인터뷰
        Member otherMember2 = memberRepository.save(MemberFixtureBuilder.builder().nickname("이영희").build());
        Interview otherInterview2 = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(otherMember2).rootQuestion(rootQuestion).likeCount(5L)
                        .build());
        Question otherFirstQuestion2 = questionRepository.save(
                QuestionFixtureBuilder.builder().interview(otherInterview2).content("자바의 특징은?").build());
        answerRepository.save(
                AnswerFixtureBuilder.builder().question(otherFirstQuestion2).content("다른 루트 질문 답변")
                        .answerRank(AnswerRank.B).build());

        interview.evaluate("총 피드백", 50);
        interviewRepository.save(interview);

        // when
        InterviewResultResponse result = interviewService.findMyInterviewResult(interview.getId(),
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0"));

        // then
        assertThat(result.rootQuestionReferenceAnswers())
                .extracting(RootQuestionReferenceAnswer::answerContent)
                .containsExactly("다른 루트 질문 답변");
    }

    @Test
    void 시스템_설계_면접은_기존_결과_조회_진행_확인_좋아요_취소에서_존재하지_않는_인터뷰로_거절한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());
        MemberAuth memberAuth = new MemberAuth(member.getId());
        ClientIp clientIp = new ClientIp("0.0.0.0");

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> interviewService.findMyInterviewResult(interview.getId(), memberAuth,
                        clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.findOtherMemberInterviewResult(interview.getId(),
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                        memberAuth, clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.unlikeInterview(interview.getId(), memberAuth))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다.")
        );
    }

    // 시스템 설계는 question 행이 없어, 막지 않으면 진행 중인 면접의 진행 확인이 마지막 질문을 꺼내다 500이 난다.
    @Test
    void 진행_중인_시스템_설계_면접은_기존_진행_확인에서_존재하지_않는_인터뷰로_거절한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member).build());

        // when & then
        assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0")))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("존재하지 않는 인터뷰입니다.");
    }

    @Test
    void 내_면접_목록에_시스템_설계_면접이_타입과_함께_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview categoryInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        // 진행 중인 기존 면접은 "질문 수 - 1"을 답변 수로 센다. 첫 질문에 답하고 두 번째 질문을 받았으면 1이다.
        Question firstQuestion = questionRepository.save(QuestionFixtureBuilder.builder()
                .interview(categoryInterview).content(rootQuestion.getContent()).build());
        answerRepository.save(AnswerFixtureBuilder.builder().question(firstQuestion).build());
        questionRepository.save(QuestionFixtureBuilder.builder().interview(categoryInterview).build());
        Interview systemDesignInterview = interviewRepository.save(
                InterviewFixtureBuilder.systemDesign().member(member).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null, PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses)
                .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewType,
                        InterviewSummaryResponse::interviewCategory, InterviewSummaryResponse::rootQuestion,
                        InterviewSummaryResponse::curAnswerCount)
                .containsExactly(
                        tuple(systemDesignInterview.getId(), InterviewType.SYSTEM_DESIGN, "시스템 설계", "시스템 설계 면접", 0),
                        tuple(categoryInterview.getId(), InterviewType.CATEGORY_BASED,
                                rootQuestion.getCategory().getTitle(), rootQuestion.getContent(), 1));
    }

    @Test
    void 다른_회원_면접_목록과_전체_페이지_수에_끝난_시스템_설계_면접이_들어간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        for (int i = 0; i < 3; i++) {
            interviewRepository.save(InterviewFixtureBuilder.builder()
                    .member(member).rootQuestion(rootQuestion).interviewState(InterviewState.FINISHED).totalScore(10)
                    .finishedAt(LocalDateTime.now()).build());
        }
        Interview systemDesign1 = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());
        Interview systemDesign2 = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());

        // when
        InterviewSummaryResponses responses = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), PageRequest.of(0, 3, Sort.by(Direction.DESC, "id")));

        // then
        assertAll(
                () -> assertThat(responses.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId)
                        .startsWith(systemDesign2.getId(), systemDesign1.getId()),
                () -> assertThat(responses.interviewSummaries())
                        .filteredOn(summary -> summary.interviewType() == InterviewType.SYSTEM_DESIGN)
                        .extracting(InterviewSummaryResponse::interviewCategory, InterviewSummaryResponse::rootQuestion)
                        .containsExactly(tuple("시스템 설계", "시스템 설계 면접"), tuple("시스템 설계", "시스템 설계 면접")),
                () -> assertThat(responses.totalPageCount()).isEqualTo(2L)
        );
    }

    @Test
    void 비회원이_시스템_설계_면접_id로_기존_결과_조회와_진행_확인을_하면_존재하지_않는_인터뷰로_거절한다() {
        // given
        ClientIp clientIp = new ClientIp("127.0.0.1");
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(null)
                .guestIp(clientIp.address())
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> interviewService.findMyInterviewResult(interview.getId(),
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다.")
        );
    }

    @Test
    void 코드_리뷰_면접은_기존_결과_조회_진행_확인_좋아요_취소에서_존재하지_않는_인터뷰로_거절한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.codeReview()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());
        MemberAuth memberAuth = new MemberAuth(member.getId());
        ClientIp clientIp = new ClientIp("0.0.0.0");

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> interviewService.findMyInterviewResult(interview.getId(), memberAuth,
                        clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.findOtherMemberInterviewResult(interview.getId(),
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                        memberAuth, clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.unlikeInterview(interview.getId(), memberAuth))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다.")
        );
    }

    // 코드 리뷰도 question 행이 없어, 막지 않으면 진행 중인 면접의 진행 확인이 마지막 질문을 꺼내다 500이 난다.
    @Test
    void 진행_중인_코드_리뷰_면접은_기존_진행_확인에서_존재하지_않는_인터뷰로_거절한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.codeReview().member(member).build());

        // when & then
        assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                new MemberAuth(member.getId()), new ClientIp("0.0.0.0")))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("존재하지 않는 인터뷰입니다.");
    }

    @Test
    void 비회원이_코드_리뷰_면접_id로_기존_결과_조회와_진행_확인을_하면_존재하지_않는_인터뷰로_거절한다() {
        // given
        ClientIp clientIp = new ClientIp("127.0.0.1");
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.codeReview()
                .member(null)
                .guestIp(clientIp.address())
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> interviewService.findMyInterviewResult(interview.getId(),
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다."),
                () -> assertThatThrownBy(() -> interviewService.checkInterview(interview.getId(), InterviewMode.TEXT,
                        MemberAuth.notAuthenticated(), clientIp))
                        .isInstanceOf(BadRequestException.class)
                        .hasMessage("존재하지 않는 인터뷰입니다.")
        );
    }

    // code_review_interview 행(문제 제목·답변 수)은 다음 커밋들에서 붙는다. 지금은 면접 행만 있어 기본 문구와 답변 수 0이다.
    @Test
    void 내_면접_목록에_코드_리뷰_면접이_타입과_함께_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview categoryInterview = interviewRepository.save(
                InterviewFixtureBuilder.builder().member(member).rootQuestion(rootQuestion).build());
        questionRepository.save(QuestionFixtureBuilder.builder()
                .interview(categoryInterview).content(rootQuestion.getContent()).build());
        Interview codeReviewInterview = interviewRepository.save(
                InterviewFixtureBuilder.codeReview().member(member).build());

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null, PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses)
                .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewType,
                        InterviewSummaryResponse::interviewCategory, InterviewSummaryResponse::rootQuestion,
                        InterviewSummaryResponse::maxQuestionCount, InterviewSummaryResponse::curAnswerCount)
                .containsExactly(
                        tuple(codeReviewInterview.getId(), InterviewType.CODE_REVIEW, "코드 리뷰", "코드 리뷰 면접", 4, 0),
                        tuple(categoryInterview.getId(), InterviewType.CATEGORY_BASED,
                                rootQuestion.getCategory().getTitle(), rootQuestion.getContent(), 3, 0));
    }

    @Test
    void 다른_회원_면접_목록과_전체_페이지_수에_끝난_코드_리뷰_면접이_들어간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        for (int i = 0; i < 3; i++) {
            interviewRepository.save(InterviewFixtureBuilder.builder()
                    .member(member).rootQuestion(rootQuestion).interviewState(InterviewState.FINISHED).totalScore(10)
                    .finishedAt(LocalDateTime.now()).build());
        }
        Interview codeReview = interviewRepository.save(InterviewFixtureBuilder.codeReview()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());

        // when
        InterviewSummaryResponses responses = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), PageRequest.of(0, 3, Sort.by(Direction.DESC, "id")));

        // then
        assertAll(
                () -> assertThat(responses.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId)
                        .startsWith(codeReview.getId()),
                () -> assertThat(responses.interviewSummaries())
                        .filteredOn(summary -> summary.interviewType() == InterviewType.CODE_REVIEW)
                        .extracting(InterviewSummaryResponse::interviewCategory, InterviewSummaryResponse::rootQuestion)
                        .containsExactly(tuple("코드 리뷰", "코드 리뷰 면접")),
                () -> assertThat(responses.totalPageCount()).isEqualTo(2L)
        );
    }

    @Test
    void 내_면접_목록의_시스템_설계_행은_문제_제목과_저장된_답변_수를_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member).build());
        saveSystemDesignInterview(interview, 3, 2);

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null, PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses)
                .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                        InterviewSummaryResponse::curAnswerCount)
                .containsExactly(tuple(interview.getId(), SystemDesignProblemTestSupport.TITLE, 2));
    }

    @Test
    void 다른_회원_면접_목록의_시스템_설계_행은_문제_제목을_보인다() {
        // given
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member targetMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(targetMember)
                .interviewState(InterviewState.FINISHED)
                .totalScore(30)
                .finishedAt(LocalDateTime.now())
                .build());
        saveSystemDesignInterview(interview, 6, 6);
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        InterviewSummaryResponses authenticated = interviewService.findOtherMemberInterviews(targetMember.getId(),
                new MemberAuth(readerMember.getId()), pageRequest);
        InterviewSummaryResponses unauthenticated = interviewService.findOtherMemberInterviews(targetMember.getId(),
                MemberAuth.notAuthenticated(), pageRequest);

        // then
        assertAll(
                () -> assertThat(authenticated.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                                InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(tuple(interview.getId(), SystemDesignProblemTestSupport.TITLE, null)),
                () -> assertThat(unauthenticated.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                                InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(tuple(interview.getId(), SystemDesignProblemTestSupport.TITLE, null))
        );
    }

    @Test
    void 기존_면접_행의_표시_질문과_답변_수는_그대로다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview finishedInterview = interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(member)
                .rootQuestion(rootQuestion)
                .interviewState(InterviewState.FINISHED)
                .totalScore(10)
                .finishedAt(LocalDateTime.now())
                .build());
        for (int i = 0; i < 3; i++) {
            questionRepository.save(QuestionFixtureBuilder.builder().interview(finishedInterview).build());
        }
        Interview inProgressInterview = interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(member)
                .rootQuestion(rootQuestion)
                .build());
        questionRepository.save(QuestionFixtureBuilder.builder().interview(inProgressInterview).build());
        questionRepository.save(QuestionFixtureBuilder.builder().interview(inProgressInterview).build());
        // 같은 페이지에 시스템 설계 행이 있어 시스템 설계 조회가 나가도 기존 행의 값은 바뀌지 않는다.
        Interview systemDesignInterview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(30)
                .finishedAt(LocalDateTime.now())
                .build());
        saveSystemDesignInterview(systemDesignInterview, 6, 6);
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), pageRequest);

        // then
        assertAll(
                () -> assertThat(mine)
                        .filteredOn(summary -> summary.interviewType() == InterviewType.CATEGORY_BASED)
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                                InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(
                                tuple(inProgressInterview.getId(), rootQuestion.getContent(), 1),
                                tuple(finishedInterview.getId(), rootQuestion.getContent(), 3)),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .filteredOn(summary -> summary.interviewType() == InterviewType.CATEGORY_BASED)
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                                InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(tuple(finishedInterview.getId(), rootQuestion.getContent(), null))
        );
    }

    @Test
    void 시스템_설계_행이_없는_시스템_설계_면접은_기본_문구와_답변_수_0을_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        // interview 행만 있고 system_design_interview 행은 없다.
        interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(0)
                .finishedAt(LocalDateTime.now())
                .build());
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), pageRequest);

        // then
        assertAll(
                () -> assertThat(mine)
                        .extracting(InterviewSummaryResponse::rootQuestion, InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(tuple("시스템 설계 면접", 0)),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .extracting(InterviewSummaryResponse::rootQuestion)
                        .containsExactly("시스템 설계 면접")
        );
    }

    @Test
    void 끝난_시스템_설계_행의_score는_리포트_점수가_아니라_등급_점수_합이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(30)
                .finishedAt(LocalDateTime.now())
                .build());
        systemDesignInterviewRepository.save(SystemDesignInterviewFixtureBuilder.builder()
                .interview(interview)
                .problem(systemDesignProblemTestSupport.saveProblem())
                .stage(SystemDesignStage.DEEP_DIVE)
                .reportScore(73)
                .build());
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), pageRequest);

        // then
        assertAll(
                () -> assertThat(mine).extracting(InterviewSummaryResponse::score).containsExactly(30),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .extracting(InterviewSummaryResponse::score)
                        .containsExactly(30)
        );
    }

    @Test
    void 회원_목록에_시스템_설계_행이_여러_개여도_시스템_설계_조회는_한_번만_나간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        for (int i = 0; i < 3; i++) {
            Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                    .member(member)
                    .interviewState(InterviewState.FINISHED)
                    .totalScore(30)
                    .finishedAt(LocalDateTime.now())
                    .build());
            saveSystemDesignInterview(interview, 6, 6);
        }
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        long systemDesignSelectCount = countSystemDesignSelects(() -> interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), pageRequest));

        // then
        assertThat(systemDesignSelectCount).isOne();
    }

    @Test
    void 내_목록에_시스템_설계_행이_여러_개여도_시스템_설계_조회는_한_번만_나간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview inProgressInterview = interviewRepository.save(
                InterviewFixtureBuilder.systemDesign().member(member).build());
        saveSystemDesignInterview(inProgressInterview, 3, 2);
        for (int i = 0; i < 2; i++) {
            Interview finishedInterview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                    .member(member)
                    .interviewState(InterviewState.FINISHED)
                    .totalScore(30)
                    .finishedAt(LocalDateTime.now())
                    .build());
            saveSystemDesignInterview(finishedInterview, 6, 6);
        }
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        long systemDesignSelectCount = countSystemDesignSelects(() -> interviewService.findMyInterviews(
                new MemberAuth(member.getId()), null, pageRequest));

        // then
        assertThat(systemDesignSelectCount).isOne();
    }

    @Test
    void 시스템_설계_행이_없는_페이지는_시스템_설계_조회를_하지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(member)
                .rootQuestion(rootQuestion)
                .interviewState(InterviewState.FINISHED)
                .totalScore(10)
                .finishedAt(LocalDateTime.now())
                .build());
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        long myListSelectCount = countSystemDesignSelects(() -> interviewService.findMyInterviews(
                new MemberAuth(member.getId()), null, pageRequest));
        long memberListSelectCount = countSystemDesignSelects(() -> interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), pageRequest));

        // then
        assertAll(
                () -> assertThat(myListSelectCount).isZero(),
                () -> assertThat(memberListSelectCount).isZero()
        );
    }

    // 답변 수는 저장된 꼬리질문 답변 수에 평가가 끝난 리뷰 1을 더한 값이다(리뷰도 한 번의 답이다). 평가 중인 리뷰는 세지 않는다.
    @Test
    void 내_면접_목록의_코드_리뷰_행은_문제_제목과_평가가_끝난_리뷰를_더한_답변_수를_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview submitted = codeReviewInterviewTestSupport.saveSubmittedReview(member).getInterview();
        Interview followUp = codeReviewInterviewTestSupport.saveEvaluatedReview(member, 1).getInterview();
        Interview finished = codeReviewInterviewTestSupport.saveFinished(member).getInterview();

        // when
        List<InterviewSummaryResponse> responses = interviewService.findMyInterviews(new MemberAuth(member.getId()),
                null, PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses)
                .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::rootQuestion,
                        InterviewSummaryResponse::curAnswerCount, InterviewSummaryResponse::maxQuestionCount)
                .containsExactly(
                        tuple(finished.getId(), CodeReviewSeedProblem.TITLE, 4, 4),
                        tuple(followUp.getId(), CodeReviewSeedProblem.TITLE, 2, 4),
                        tuple(submitted.getId(), CodeReviewSeedProblem.TITLE, 0, 4));
    }

    @Test
    void 다른_회원_면접_목록의_코드_리뷰_행은_문제_제목을_보이고_score는_등급_점수_합이다() {
        // given
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member targetMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview finished = codeReviewInterviewTestSupport.saveFinished(targetMember).getInterview();

        // when
        InterviewSummaryResponses responses = interviewService.findOtherMemberInterviews(targetMember.getId(),
                new MemberAuth(readerMember.getId()), PageRequest.of(0, 10, Sort.by(Direction.DESC, "id")));

        // then
        assertThat(responses.interviewSummaries())
                .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewType,
                        InterviewSummaryResponse::rootQuestion, InterviewSummaryResponse::score)
                .containsExactly(tuple(finished.getId(), InterviewType.CODE_REVIEW, CodeReviewSeedProblem.TITLE,
                        CodeReviewInterviewTestSupport.FINISHED_TOTAL_SCORE));
    }

    @Test
    void 코드_리뷰_행이_없는_코드_리뷰_면접은_기본_문구와_답변_수_0을_보인다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        // interview 행만 있고 code_review_interview 행은 없다.
        codeReviewInterviewTestSupport.saveFinishedInterviewRowOnly(member, 0);
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                MemberAuth.notAuthenticated(), pageRequest);

        // then
        assertAll(
                () -> assertThat(mine)
                        .extracting(InterviewSummaryResponse::rootQuestion, InterviewSummaryResponse::curAnswerCount)
                        .containsExactly(tuple("코드 리뷰 면접", 0)),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .extracting(InterviewSummaryResponse::rootQuestion)
                        .containsExactly("코드 리뷰 면접")
        );
    }

    @Test
    void 목록에_코드_리뷰_행이_여러_개여도_코드_리뷰_조회는_한_번만_나간다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        codeReviewInterviewTestSupport.saveEvaluatedReview(member, 1);
        codeReviewInterviewTestSupport.saveFinished(member);
        codeReviewInterviewTestSupport.saveFinished(member);
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        long myListSelectCount = countCodeReviewSelects(() -> interviewService.findMyInterviews(
                new MemberAuth(member.getId()), null, pageRequest));
        long memberListSelectCount = countCodeReviewSelects(() -> interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), pageRequest));

        // then
        assertAll(
                () -> assertThat(myListSelectCount).isOne(),
                () -> assertThat(memberListSelectCount).isOne()
        );
    }

    // 코드 리뷰 면접에는 조회수(다른 회원의 결과 조회)도 답변 메모도 없다. 목록의 코드 리뷰 행은 조회수를 Redis에서 찾지 않고 메모 쿼리도
    // 보내지 않는다(교차 리뷰 #9). 끝난 행은 조회수가 면접 행의 값(0)이고 메모는 0·없음이다. 진행 중인 행은 전과 같이 null이다.
    @Test
    void 목록의_코드_리뷰_행은_조회수_Redis와_답변_메모_쿼리_없이_빈_값을_준다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview inProgress = codeReviewInterviewTestSupport.saveEvaluatedReview(member, 1).getInterview();
        Interview finished = codeReviewInterviewTestSupport.saveFinished(member).getInterview();
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));
        long memoStatementsBefore = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST);

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                new MemberAuth(readerMember.getId()), pageRequest);

        // then
        long memoStatements = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST) - memoStatementsBefore;
        assertAll(
                () -> assertThat(memoStatements).isZero(),
                () -> verify(redissonClient, never()).getBucket(
                        startsWith(InterviewViewCountService.INTERVIEW_VIEW_COUNT_KEY_PREFIX), any(Codec.class)),
                () -> assertThat(mine)
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewViewCount,
                                InterviewSummaryResponse::submittedAnswerMemoCount,
                                InterviewSummaryResponse::hasTempAnswerMemo)
                        .containsExactly(tuple(finished.getId(), 0L, 0, false),
                                tuple(inProgress.getId(), null, null, null)),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewViewCount,
                                InterviewSummaryResponse::submittedAnswerMemoCount)
                        .containsExactly(tuple(finished.getId(), 0L, 0))
        );
    }

    // 시스템 설계 면접에도 조회수(기존 다른 회원 결과 조회만 올린다)와 답변 메모(기존 answer 행에 붙는다)가 없다. 목록의 시스템 설계 행도 코드
    // 리뷰 행처럼 조회수를 Redis에서 찾지 않고 메모 쿼리를 보내지 않는다. 값은 전과 같다: 끝난 행은 조회수가 면접 행의 값(0)이고 메모는
    // 0·없음, 진행 중인 행은 null이다. 같은 테스트의 기존 면접 행은 전처럼 Redis와 메모 쿼리를 써서, 0 단언이 늘 0인 측정이 아님을 보인다.
    @Test
    void 목록의_시스템_설계_행은_조회수_Redis와_답변_메모_쿼리_없이_같은_값을_준다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member readerMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview inProgress = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member).build());
        saveSystemDesignInterview(inProgress, 3, 2);
        Interview finished = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(30)
                .finishedAt(LocalDateTime.now())
                .build());
        saveSystemDesignInterview(finished, 6, 6);
        Member tailQuestionMember = memberRepository.save(MemberFixtureBuilder.builder().build());
        RootQuestion rootQuestion = rootQuestionRepository.save(RootQuestionFixtureBuilder.builder().build());
        Interview tailQuestionInterview = interviewRepository.save(InterviewFixtureBuilder.builder()
                .member(tailQuestionMember)
                .rootQuestion(rootQuestion)
                .interviewState(InterviewState.FINISHED)
                .build());
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));
        long memoStatementsBefore = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST);

        // when
        List<InterviewSummaryResponse> mine = interviewService.findMyInterviews(new MemberAuth(member.getId()), null,
                pageRequest);
        InterviewSummaryResponses ofOtherMember = interviewService.findOtherMemberInterviews(member.getId(),
                new MemberAuth(readerMember.getId()), pageRequest);
        long memoStatements = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST) - memoStatementsBefore;
        long tailQuestionMemoStatementsBefore = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST);
        interviewService.findMyInterviews(new MemberAuth(tailQuestionMember.getId()), null, pageRequest);
        interviewService.findOtherMemberInterviews(tailQuestionMember.getId(), new MemberAuth(readerMember.getId()),
                pageRequest);
        long tailQuestionMemoStatements = performanceSchemaProbe.countStatements(ANSWER_MEMO_DIGEST)
                - tailQuestionMemoStatementsBefore;

        // then
        assertAll(
                () -> assertThat(memoStatements).isZero(),
                () -> assertThat(tailQuestionMemoStatements).isPositive(),
                () -> verify(redissonClient, never()).getBucket(
                        eq(InterviewViewCountService.INTERVIEW_VIEW_COUNT_KEY_PREFIX + inProgress.getId()),
                        any(Codec.class)),
                () -> verify(redissonClient, never()).getBucket(
                        eq(InterviewViewCountService.INTERVIEW_VIEW_COUNT_KEY_PREFIX + finished.getId()),
                        any(Codec.class)),
                () -> verify(redissonClient, atLeastOnce()).getBucket(
                        eq(InterviewViewCountService.INTERVIEW_VIEW_COUNT_KEY_PREFIX + tailQuestionInterview.getId()),
                        any(Codec.class)),
                () -> assertThat(mine)
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewViewCount,
                                InterviewSummaryResponse::submittedAnswerMemoCount,
                                InterviewSummaryResponse::hasTempAnswerMemo)
                        .containsExactly(tuple(finished.getId(), 0L, 0, false),
                                tuple(inProgress.getId(), null, null, null)),
                () -> assertThat(ofOtherMember.interviewSummaries())
                        .extracting(InterviewSummaryResponse::interviewId, InterviewSummaryResponse::interviewViewCount,
                                InterviewSummaryResponse::submittedAnswerMemoCount)
                        .containsExactly(tuple(finished.getId(), 0L, 0))
        );
    }

    @Test
    void 코드_리뷰_행이_없는_페이지는_코드_리뷰_조회를_하지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.systemDesign()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalScore(30)
                .finishedAt(LocalDateTime.now())
                .build());
        saveSystemDesignInterview(interview, 6, 6);
        PageRequest pageRequest = PageRequest.of(0, 10, Sort.by(Direction.DESC, "id"));

        // when
        long myListSelectCount = countCodeReviewSelects(() -> interviewService.findMyInterviews(
                new MemberAuth(member.getId()), null, pageRequest));
        long memberListSelectCount = countCodeReviewSelects(() -> interviewService.findOtherMemberInterviews(
                member.getId(), MemberAuth.notAuthenticated(), pageRequest));

        // then
        assertAll(
                () -> assertThat(myListSelectCount).isZero(),
                () -> assertThat(memberListSelectCount).isZero()
        );
    }

    // 기준 질문 1~questionCount번을 내고 그중 앞에서부터 answerCount개에 답한 system_design_interview 행을 저장한다.
    private void saveSystemDesignInterview(Interview interview, int questionCount, int answerCount) {
        SystemDesignProblem problem = systemDesignProblemTestSupport.saveProblem();
        SystemDesignInterview systemDesignInterview = systemDesignInterviewRepository.save(
                SystemDesignInterviewFixtureBuilder.builder()
                        .interview(interview)
                        .problem(problem)
                        .stage(questionCount == 0 ? SystemDesignStage.REQUIREMENTS
                                : SystemDesignStage.ofQuestionOrder(questionCount))
                        .build());
        for (int questionOrder = 1; questionOrder <= questionCount; questionOrder++) {
            SystemDesignQuestion question = systemDesignQuestionRepository.save(
                    SystemDesignQuestionFixtureBuilder.builder()
                            .systemDesignInterview(systemDesignInterview)
                            .problemQuestion(systemDesignProblemQuestionRepository
                                    .findByProblemAndQuestionOrder(problem, questionOrder).orElseThrow())
                            .build());
            if (questionOrder <= answerCount) {
                systemDesignAnswerRepository.save(SystemDesignAnswerFixtureBuilder.builder()
                        .question(question)
                        .build());
            }
        }
    }

    // 시스템 설계 테이블을 읽은 SELECT 수. JPQL은 쿼리 문자열로, 파생 쿼리는 SQL 문자열로, 연관 지연 로딩은 엔티티 fetch로 센다.
    // 통계는 이 테스트 동안에만 켜고 끈다. 운영·테스트 설정은 바꾸지 않는다.
    private long countSystemDesignSelects(Runnable action) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            action.run();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
        long queryCount = Arrays.stream(statistics.getQueries())
                .filter(query -> query.contains("SystemDesign") || query.contains("system_design"))
                .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionCount())
                .sum();
        long fetchCount = Arrays.stream(statistics.getEntityNames())
                .filter(entityName -> entityName.contains("SystemDesign"))
                .mapToLong(entityName -> statistics.getEntityStatistics(entityName).getFetchCount())
                .sum();
        statistics.clear();
        return queryCount + fetchCount;
    }

    // 코드 리뷰 테이블을 읽은 SELECT 수(countSystemDesignSelects와 같은 방법).
    private long countCodeReviewSelects(Runnable action) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            action.run();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
        long queryCount = Arrays.stream(statistics.getQueries())
                .filter(query -> query.contains("CodeReview") || query.contains("code_review"))
                .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionCount())
                .sum();
        long fetchCount = Arrays.stream(statistics.getEntityNames())
                .filter(entityName -> entityName.contains("CodeReview"))
                .mapToLong(entityName -> statistics.getEntityStatistics(entityName).getFetchCount())
                .sum();
        statistics.clear();
        return queryCount + fetchCount;
    }
}
