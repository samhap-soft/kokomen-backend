package com.samhap.kokomen.interview.domain.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemFixtureBuilder;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CodeReviewInterviewTest {

    @Test
    void 시작하면_리뷰_단계이고_리뷰_제출본과_평가가_없다() {
        Interview interview = InterviewFixtureBuilder.codeReview().build();
        CodeReviewProblem problem = CodeReviewProblemFixtureBuilder.builder().build();

        CodeReviewInterview codeReviewInterview = CodeReviewInterview.start(interview, problem);

        assertAll(
                () -> assertThat(codeReviewInterview.getInterview()).isSameAs(interview),
                () -> assertThat(codeReviewInterview.getProblem()).isSameAs(problem),
                () -> assertThat(codeReviewInterview.getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(codeReviewInterview.getReviewSummary()).isNull(),
                () -> assertThat(codeReviewInterview.getReviewAnswerRank()).isNull(),
                () -> assertThat(codeReviewInterview.getReviewFeedback()).isNull(),
                () -> assertThat(codeReviewInterview.getReportScore()).isNull(),
                () -> assertThat(codeReviewInterview.isReviewSubmitted()).isFalse(),
                () -> assertThat(codeReviewInterview.isReviewEvaluated()).isFalse()
        );
    }

    // 총평은 빈 문자열이어도(코멘트만 낸 리뷰) 제출본이다. 평가에 실패한 리뷰는 같은 단계에서 다시 낸다.
    @Test
    void 리뷰_단계에서는_리뷰를_내고_다시_낼_수_있다() {
        CodeReviewInterview codeReviewInterview = CodeReviewInterviewFixtureBuilder.builder().build();

        codeReviewInterview.submitReview("");
        boolean submittedWithEmptySummary = codeReviewInterview.isReviewSubmitted();
        codeReviewInterview.submitReview("다시 낸 총평");

        assertAll(
                () -> assertThat(submittedWithEmptySummary).isTrue(),
                () -> assertThat(codeReviewInterview.getReviewSummary()).isEqualTo("다시 낸 총평"),
                () -> assertThat(codeReviewInterview.getStage()).isEqualTo(CodeReviewStage.REVIEW)
        );
    }

    @Test
    void 평가가_끝난_리뷰나_끝난_면접에는_리뷰를_다시_내지_못한다() {
        CodeReviewInterview evaluated = CodeReviewInterviewFixtureBuilder.builder()
                .stage(CodeReviewStage.FOLLOW_UP).reviewSummary("총평").reviewAnswerRank(AnswerRank.B)
                .reviewFeedback("피드백").build();
        CodeReviewInterview finished = CodeReviewInterviewFixtureBuilder.builder()
                .interview(InterviewFixtureBuilder.codeReview().interviewState(InterviewState.FINISHED).build())
                .build();

        assertAll(
                () -> assertThatThrownBy(() -> evaluated.submitReview("다시"))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("이미 리뷰를 제출했어요."),
                () -> assertThatThrownBy(finished::validateReviewSubmittable)
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("이미 리뷰를 제출했어요.")
        );
    }

    @Test
    void 리뷰_평가를_마치면_꼬리질문_단계가_되고_피드백은_2000자로_자른다() {
        CodeReviewInterview codeReviewInterview = CodeReviewInterviewFixtureBuilder.builder().build();
        codeReviewInterview.submitReview("총평");

        codeReviewInterview.completeReview(AnswerRank.C, "가".repeat(2100));

        assertAll(
                () -> assertThat(codeReviewInterview.getStage()).isEqualTo(CodeReviewStage.FOLLOW_UP),
                () -> assertThat(codeReviewInterview.isReviewEvaluated()).isTrue(),
                () -> assertThat(codeReviewInterview.getReviewAnswerRank()).isEqualTo(AnswerRank.C),
                () -> assertThat(codeReviewInterview.getReviewFeedback()).hasSize(2000)
        );
    }

    @Test
    void 제출본이_없거나_이미_평가한_리뷰는_평가를_저장하지_않는다() {
        CodeReviewInterview notSubmitted = CodeReviewInterviewFixtureBuilder.builder().build();
        CodeReviewInterview evaluated = CodeReviewInterviewFixtureBuilder.builder()
                .stage(CodeReviewStage.FOLLOW_UP).reviewSummary("총평").reviewAnswerRank(AnswerRank.B)
                .reviewFeedback("피드백").build();

        assertAll(
                () -> assertThatThrownBy(() -> notSubmitted.completeReview(AnswerRank.A, "피드백"))
                        .isInstanceOf(IllegalStateException.class),
                () -> assertThatThrownBy(() -> evaluated.completeReview(AnswerRank.A, "피드백"))
                        .isInstanceOf(IllegalStateException.class)
        );
    }

    // 지금 답할 질문은 진행 중인 면접에서 답이 없는 마지막 질문이다.
    @Test
    void 지금_질문은_진행_중인_면접의_답이_없는_마지막_질문이다() {
        CodeReviewInterview inProgress = evaluatedInterview(InterviewState.IN_PROGRESS);
        CodeReviewQuestion first = question(inProgress, 1, 11L);
        CodeReviewQuestion second = question(inProgress, 2, 12L);
        CodeReviewInterview finished = evaluatedInterview(InterviewState.FINISHED);

        assertAll(
                () -> assertThat(inProgress.findCurrentQuestion(List.of(), Set.of())).isEmpty(),
                () -> assertThat(inProgress.findCurrentQuestion(List.of(first), Set.of())).contains(first),
                () -> assertThat(inProgress.findCurrentQuestion(List.of(first, second), Set.of(11L))).contains(second),
                () -> assertThat(inProgress.findCurrentQuestion(List.of(first, second), Set.of(11L, 12L))).isEmpty(),
                () -> assertThat(finished.findCurrentQuestion(List.of(first), Set.of())).isEmpty()
        );
    }

    // 목과 같이 끝난 면접 → 리뷰 단계 → 질문 순번 순서로 보고 처음 어긴 것을 409로 알린다.
    @Test
    void 답변_가능_검사는_끝난_면접_리뷰_단계_질문_순번_순서로_409를_낸다() {
        CodeReviewInterview finishedInReview = CodeReviewInterviewFixtureBuilder.builder()
                .interview(InterviewFixtureBuilder.codeReview().interviewState(InterviewState.FINISHED).build())
                .build();
        CodeReviewInterview reviewing = CodeReviewInterviewFixtureBuilder.builder().reviewSummary("총평").build();
        CodeReviewInterview followUp = evaluatedInterview(InterviewState.IN_PROGRESS);

        assertAll(
                () -> assertThatThrownBy(() -> finishedInReview.validateAnswerable(1, null))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("이미 끝난 면접이에요."),
                () -> assertThatThrownBy(() -> reviewing.validateAnswerable(1, null))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("리뷰를 제출하고 평가가 끝난 뒤에 답할 수 있어요."),
                () -> assertThatThrownBy(() -> followUp.validateAnswerable(2, 1))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("지금 질문이 아니에요."),
                () -> assertThatThrownBy(() -> followUp.validateAnswerable(null, 1))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("지금 질문이 아니에요."),
                () -> assertThatCode(() -> followUp.validateAnswerable(1, 1)).doesNotThrowAnyException()
        );
    }

    @Test
    void 리포트_점수는_0에서_100이어야_한다() {
        CodeReviewInterview codeReviewInterview = evaluatedInterview(InterviewState.IN_PROGRESS);

        assertAll(
                () -> assertThatThrownBy(() -> codeReviewInterview.finish(-1))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatThrownBy(() -> codeReviewInterview.finish(101))
                        .isInstanceOf(IllegalArgumentException.class),
                () -> assertThatCode(() -> codeReviewInterview.finish(100)).doesNotThrowAnyException(),
                () -> assertThat(codeReviewInterview.getReportScore()).isEqualTo(100)
        );
    }

    @Test
    void 끝나지_않은_면접의_리포트는_409로_거절한다() {
        assertAll(
                () -> assertThatThrownBy(() -> evaluatedInterview(InterviewState.IN_PROGRESS).validateReportReady())
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("면접이 끝나야 리포트를 볼 수 있어요."),
                () -> assertThatCode(() -> evaluatedInterview(InterviewState.FINISHED).validateReportReady())
                        .doesNotThrowAnyException()
        );
    }

    private static CodeReviewInterview evaluatedInterview(InterviewState interviewState) {
        return CodeReviewInterviewFixtureBuilder.builder()
                .interview(InterviewFixtureBuilder.codeReview().interviewState(interviewState).build())
                .stage(CodeReviewStage.FOLLOW_UP)
                .reviewSummary("총평")
                .reviewAnswerRank(AnswerRank.B)
                .reviewFeedback("피드백")
                .build();
    }

    private static CodeReviewQuestion question(CodeReviewInterview codeReviewInterview, int questionOrder, Long id) {
        CodeReviewQuestion question = new CodeReviewQuestion(codeReviewInterview, questionOrder, "질문 " + questionOrder);
        ReflectionTestUtils.setField(question, "id", id);
        return question;
    }
}
