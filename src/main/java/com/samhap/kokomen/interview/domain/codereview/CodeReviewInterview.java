package com.samhap.kokomen.interview.domain.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.INTERVIEW_FINISHED;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.NOT_CURRENT_QUESTION;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REPORT_NOT_READY;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REVIEW_ALREADY_SUBMITTED;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REVIEW_NOT_EVALUATED;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.domain.BaseEntity;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 코드 리뷰 면접의 단계와 리뷰. interview 행과 1:1이고, interview 행이 소유자·면접 상태·종료 시각·종합 피드백·등급 합 점수를, 이 행이
 * 단계·리뷰 제출본(총평)·리뷰 평가(등급·피드백)·리포트 점수를 갖는다. 코멘트는 code_review_comment 행이다.
 *
 * <p>리뷰 제출본은 평가 전에 저장한다(reviewSummary가 있으면 제출본이 있다). 평가 중이거나 평가에 실패한 리뷰도 면접 조회가 그대로
 * 돌려주고, 프론트는 실패한 리뷰를 이 제출본으로 다시 낸다. 평가가 끝나면 단계가 FOLLOW_UP이 된다. 단계·순번을 어긴 요청은 409다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_interview", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_interview_interview_id", columnNames = {"interview_id"})
}, indexes = {
        @Index(name = "idx_code_review_interview_problem_id", columnList = "problem_id")
})
public class CodeReviewInterview extends BaseEntity {

    // 리뷰 1번 + 꼬리질문 3개. interview.max_question_count와 응답의 max_question_count다.
    public static final int MAX_QUESTION_COUNT = 4;
    public static final int FOLLOW_UP_QUESTION_COUNT = 3;
    public static final int MAX_REVIEW_FEEDBACK_LENGTH = 2_000;

    private static final int MIN_REPORT_SCORE = 0;
    private static final int MAX_REPORT_SCORE = 100;

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "interview_id", nullable = false)
    private Interview interview;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "problem_id", nullable = false)
    private CodeReviewProblem problem;

    @Column(name = "stage", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewStage stage;

    // 없으면 리뷰를 내지 않았다. 코멘트만 낸 리뷰는 빈 문자열이다.
    @Column(name = "review_summary", length = CodeReviewSubmission.MAX_SUMMARY_LENGTH)
    private String reviewSummary;

    @Column(name = "review_answer_rank", length = 20)
    @Enumerated(EnumType.STRING)
    private AnswerRank reviewAnswerRank;

    @Column(name = "review_feedback", length = MAX_REVIEW_FEEDBACK_LENGTH)
    private String reviewFeedback;

    @Column(name = "report_score")
    private Integer reportScore;

    public CodeReviewInterview(Interview interview, CodeReviewProblem problem, CodeReviewStage stage,
                               String reviewSummary, AnswerRank reviewAnswerRank, String reviewFeedback,
                               Integer reportScore) {
        if (reportScore != null) {
            validateReportScore(reportScore);
        }
        this.interview = interview;
        this.problem = problem;
        this.stage = stage;
        this.reviewSummary = reviewSummary;
        this.reviewAnswerRank = reviewAnswerRank;
        this.reviewFeedback = reviewFeedback;
        this.reportScore = reportScore;
    }

    public static CodeReviewInterview start(Interview interview, CodeReviewProblem problem) {
        return new CodeReviewInterview(interview, problem, CodeReviewStage.REVIEW, null, null, null, null);
    }

    public boolean isReviewSubmitted() {
        return reviewSummary != null;
    }

    public boolean isReviewEvaluated() {
        return stage == CodeReviewStage.FOLLOW_UP;
    }

    /**
     * 끝난 면접이나 평가가 끝난 리뷰에는 리뷰를 다시 내지 못한다(목과 같은 문구). 평가 중인 리뷰는 진행 상태(Redis)를 봐야 알 수 있어
     * 서비스가 따로 본다. 단계를 바꾸지 않으므로 진행 락을 잡기 전의 사전 검사에도 쓴다.
     */
    public void validateReviewSubmittable() {
        if (!interview.isInProgress() || stage != CodeReviewStage.REVIEW) {
            throw new ConflictException(REVIEW_ALREADY_SUBMITTED.getMessage());
        }
    }

    /**
     * 리뷰 제출본의 총평을 둔다. 평가에 실패한 리뷰를 다시 내면 덮어쓴다(코멘트는 서비스가 지우고 다시 저장한다).
     */
    public void submitReview(String summary) {
        validateReviewSubmittable();
        this.reviewSummary = summary;
    }

    /**
     * 리뷰 평가를 저장하고 꼬리질문 단계로 넘어간다. 등급은 서버가 판정으로 계산한 값이다(CodeReviewGrade).
     * LLM 피드백은 길이를 믿지 않고 저장 직전에 컬럼 한도로 자른다.
     */
    public void completeReview(AnswerRank answerRank, String feedback) {
        if (stage != CodeReviewStage.REVIEW || !isReviewSubmitted()) {
            throw new IllegalStateException("평가할 리뷰 제출본이 없습니다. stage: " + stage + ", submitted: "
                    + isReviewSubmitted());
        }
        this.stage = CodeReviewStage.FOLLOW_UP;
        this.reviewAnswerRank = answerRank;
        this.reviewFeedback = SystemDesignText.truncate(feedback, MAX_REVIEW_FEEDBACK_LENGTH);
    }

    /**
     * 지금 답할 꼬리질문. 진행 중인 면접에서 답이 없는 마지막 질문이다. 리뷰 단계에는 질문이 없고, 끝난 면접에는 없다.
     *
     * @param questions           이 면접의 꼬리질문(순번 순서)
     * @param answeredQuestionIds 답이 저장된 질문의 PK
     */
    public Optional<CodeReviewQuestion> findCurrentQuestion(List<CodeReviewQuestion> questions,
                                                            Set<Long> answeredQuestionIds) {
        if (!interview.isInProgress() || questions.isEmpty()) {
            return Optional.empty();
        }
        CodeReviewQuestion lastQuestion = questions.get(questions.size() - 1);
        if (answeredQuestionIds.contains(lastQuestion.getId())) {
            return Optional.empty();
        }
        return Optional.of(lastQuestion);
    }

    /**
     * 끝난 면접 → 리뷰 단계 → 질문 순번 순서로 보고 처음 어긴 것을 409로 알린다(목과 같은 순서와 문구).
     *
     * @param questionOrder 요청이 답하려는 질문 순번. 경로 값을 숫자로 바꾸지 못했으면 null이다
     * @param currentOrder  지금 답할 질문({@link #findCurrentQuestion})의 순번. 없으면 null이고, 어떤 순번이든 지금 질문이 아니다
     */
    public void validateAnswerable(Integer questionOrder, Integer currentOrder) {
        if (!interview.isInProgress()) {
            throw new ConflictException(INTERVIEW_FINISHED.getMessage());
        }
        if (stage != CodeReviewStage.FOLLOW_UP) {
            throw new ConflictException(REVIEW_NOT_EVALUATED.getMessage());
        }
        if (questionOrder == null || !questionOrder.equals(currentOrder)) {
            throw new ConflictException(NOT_CURRENT_QUESTION.getMessage());
        }
    }

    /**
     * 리포트 점수(0~100)를 저장한다. 면접 종료는 서비스가 같은 트랜잭션에서 {@code interview.evaluate(...)}로 한다.
     */
    public void finish(int reportScore) {
        validateReportScore(reportScore);
        this.reportScore = reportScore;
    }

    private static void validateReportScore(int reportScore) {
        if (reportScore < MIN_REPORT_SCORE || reportScore > MAX_REPORT_SCORE) {
            throw new IllegalArgumentException(
                    "리포트 점수는 %d~%d이어야 합니다: %d".formatted(MIN_REPORT_SCORE, MAX_REPORT_SCORE, reportScore));
        }
    }

    /**
     * 리포트는 면접이 끝난 뒤에만 볼 수 있다. 마지막 답변을 저장하는 트랜잭션이 리포트 점수와 종합 피드백을 함께 저장하고 면접을
     * 끝내므로, 끝난 면접에는 리포트 데이터가 모두 있다.
     */
    public void validateReportReady() {
        if (interview.isInProgress()) {
            throw new ConflictException(REPORT_NOT_READY.getMessage());
        }
    }
}
