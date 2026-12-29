package com.samhap.kokomen.interview.domain;

import com.samhap.kokomen.global.domain.BaseEntity;
import com.samhap.kokomen.global.dto.ClientIp;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignInterview;
import com.samhap.kokomen.member.domain.Member;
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
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "interview", indexes = {
        @Index(name = "idx_interview_like_count", columnList = "like_count"),
        @Index(name = "idx_interview_view_count", columnList = "view_count"),
        @Index(name = "idx_interview_member_id_root_question_id", columnList = "member_id, root_question_id"),
        @Index(name = "idx_interview_guest_ip", columnList = "guest_ip")
})
public class Interview extends BaseEntity {

    public static final int MIN_ALLOWED_MAX_QUESTION_COUNT = 3;
    public static final int MAX_ALLOWED_MAX_QUESTION_COUNT = 20;
    public static final int MAX_TOTAL_FEEDBACK_LENGTH = 2_000;
    private static final String RESUME_BASED_DISPLAY_CATEGORY = "이력서 기반";
    private static final String SYSTEM_DESIGN_DISPLAY_CATEGORY = "시스템 설계";
    private static final String SYSTEM_DESIGN_DISPLAY_QUESTION = "시스템 설계 면접";
    private static final String CODE_REVIEW_DISPLAY_CATEGORY = "코드 리뷰";
    private static final String CODE_REVIEW_DISPLAY_QUESTION = "코드 리뷰 면접";

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id")
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "root_question_id")
    private RootQuestion rootQuestion;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "generated_question_id")
    private GeneratedQuestion generatedQuestion;

    @Column(name = "max_question_count", nullable = false)
    private Integer maxQuestionCount;

    @Column(name = "interview_state", nullable = false)
    @Enumerated(EnumType.STRING)
    private InterviewState interviewState;

    @Column(name = "interview_mode", nullable = false)
    @Enumerated(EnumType.STRING)
    private InterviewMode interviewMode;

    @Column(name = "interview_type", nullable = false)
    @Enumerated(EnumType.STRING)
    private InterviewType interviewType;

    @Column(name = "total_feedback", length = MAX_TOTAL_FEEDBACK_LENGTH)
    private String totalFeedback;

    @Column(name = "total_score")
    private Integer totalScore;

    @Column(name = "like_count", nullable = false)
    private Long likeCount;

    @Column(name = "view_count", nullable = false)
    private Long viewCount;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @Column(name = "guest_ip", length = 45)
    private String guestIp;

    public Interview(
            Long id,
            Member member,
            RootQuestion rootQuestion,
            Integer maxQuestionCount,
            InterviewState interviewState,
            InterviewMode interviewMode,
            InterviewType interviewType,
            String totalFeedback,
            Integer totalScore,
            Long likeCount,
            Long viewCount,
            LocalDateTime finishedAt,
            String guestIp
    ) {
        validateMaxQuestionCount(maxQuestionCount);
        this.id = id;
        this.member = member;
        this.rootQuestion = rootQuestion;
        this.maxQuestionCount = maxQuestionCount;
        this.interviewState = interviewState;
        this.interviewMode = interviewMode;
        this.interviewType = interviewType;
        this.totalFeedback = totalFeedback;
        this.totalScore = totalScore;
        this.likeCount = likeCount;
        this.viewCount = viewCount;
        this.finishedAt = finishedAt;
        this.guestIp = guestIp;
    }

    public Interview(Member member, RootQuestion rootQuestion, Integer maxQuestionCount, InterviewMode interviewMode) {
        this(null, member, rootQuestion, maxQuestionCount, InterviewState.IN_PROGRESS, interviewMode,
                InterviewType.CATEGORY_BASED, null, null, 0L, 0L, null, null);
    }

    public Interview(Member member, RootQuestion rootQuestion, Integer maxQuestionCount, InterviewMode interviewMode,
                     InterviewType interviewType) {
        this(null, member, rootQuestion, maxQuestionCount, InterviewState.IN_PROGRESS, interviewMode,
                interviewType, null, null, 0L, 0L, null, null);
    }

    public Interview(Member member, GeneratedQuestion generatedQuestion, Integer maxQuestionCount,
                     InterviewMode interviewMode) {
        this(null, member, null, maxQuestionCount, InterviewState.IN_PROGRESS, interviewMode,
                InterviewType.RESUME_BASED, null, null, 0L, 0L, null, null);
        this.generatedQuestion = generatedQuestion;
    }

    public static Interview forGuest(RootQuestion rootQuestion, Integer maxQuestionCount, InterviewMode interviewMode,
                                     ClientIp clientIp) {
        return new Interview(null, null, rootQuestion, maxQuestionCount, InterviewState.IN_PROGRESS, interviewMode,
                InterviewType.CATEGORY_BASED, null, null, 0L, 0L, null, clientIp.address());
    }

    /**
     * 루트 질문 없이 시작하는 시스템 설계 면접. 문제·단계·다이어그램은 system_design_interview 행이 갖는다.
     */
    public static Interview forSystemDesign(Member member) {
        return new Interview(null, member, null, SystemDesignInterview.MAX_QUESTION_COUNT, InterviewState.IN_PROGRESS,
                InterviewMode.TEXT, InterviewType.SYSTEM_DESIGN, null, null, 0L, 0L, null, null);
    }

    /**
     * 루트 질문 없이 시작하는 코드 리뷰 면접(리뷰 1번 + 꼬리질문 3개). 문제·단계·리뷰는 code_review_interview 행이 갖는다.
     */
    public static Interview forCodeReview(Member member) {
        return new Interview(null, member, null, CodeReviewInterview.MAX_QUESTION_COUNT, InterviewState.IN_PROGRESS,
                InterviewMode.TEXT, InterviewType.CODE_REVIEW, null, null, 0L, 0L, null, null);
    }

    private void validateMaxQuestionCount(Integer maxQuestionCount) {
        if (maxQuestionCount < MIN_ALLOWED_MAX_QUESTION_COUNT || maxQuestionCount > MAX_ALLOWED_MAX_QUESTION_COUNT) {
            throw new BadRequestException(
                    "최대 질문 개수는 " + MIN_ALLOWED_MAX_QUESTION_COUNT + " 이상 " + MAX_ALLOWED_MAX_QUESTION_COUNT
                            + " 이하이어야 합니다.");
        }
    }

    public boolean isGuestInterview() {
        return this.member == null;
    }

    public boolean isSameGuestIp(ClientIp clientIp) {
        return isGuestInterview() && Objects.equals(this.guestIp, clientIp.address());
    }

    public boolean isInterviewee(Long memberId) {
        if (isGuestInterview()) {
            return false;
        }
        return this.member.getId().equals(memberId);
    }

    public boolean isInProgress() {
        return this.interviewState == InterviewState.IN_PROGRESS;
    }

    public void evaluate(String totalFeedback, Integer totalScore) {
        if (isInProgress()) {
            this.interviewState = InterviewState.FINISHED;
            this.totalFeedback = totalFeedback;
            this.totalScore = totalScore;
            this.finishedAt = LocalDateTime.now();
            return;
        }
        throw new BadRequestException("이미 종료된 인터뷰입니다.");
    }

    public boolean isResumeBased() {
        return this.interviewType == InterviewType.RESUME_BASED;
    }

    public boolean isLiveCoding() {
        return this.interviewType == InterviewType.LIVE_CODING;
    }

    public boolean isPersonality() {
        return this.interviewType == InterviewType.PERSONALITY;
    }

    public boolean isSystemDesign() {
        return this.interviewType == InterviewType.SYSTEM_DESIGN;
    }

    public boolean isCodeReview() {
        return this.interviewType == InterviewType.CODE_REVIEW;
    }

    public String getDisplayCategory() {
        if (isResumeBased()) {
            return RESUME_BASED_DISPLAY_CATEGORY;
        }
        if (isSystemDesign()) {
            return SYSTEM_DESIGN_DISPLAY_CATEGORY;
        }
        if (isCodeReview()) {
            return CODE_REVIEW_DISPLAY_CATEGORY;
        }
        return rootQuestion.getCategory().getTitle();
    }

    public String getDisplayQuestion() {
        if (isResumeBased()) {
            return generatedQuestion.getContent();
        }
        if (isSystemDesign()) {
            return SYSTEM_DESIGN_DISPLAY_QUESTION;
        }
        // 문제 제목은 목록 조회가 code_review_interview 행에서 따로 읽는다. 행이 없을 때의 기본 문구다.
        if (isCodeReview()) {
            return CODE_REVIEW_DISPLAY_QUESTION;
        }
        return rootQuestion.getContent();
    }
}
