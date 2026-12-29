package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;

public class CodeReviewInterviewFixtureBuilder {

    private Interview interview;
    private CodeReviewProblem problem;
    private CodeReviewStage stage;
    private String reviewSummary;
    private AnswerRank reviewAnswerRank;
    private String reviewFeedback;
    private Integer reportScore;

    public static CodeReviewInterviewFixtureBuilder builder() {
        return new CodeReviewInterviewFixtureBuilder();
    }

    public CodeReviewInterviewFixtureBuilder interview(Interview interview) {
        this.interview = interview;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder problem(CodeReviewProblem problem) {
        this.problem = problem;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder stage(CodeReviewStage stage) {
        this.stage = stage;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder reviewSummary(String reviewSummary) {
        this.reviewSummary = reviewSummary;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder reviewAnswerRank(AnswerRank reviewAnswerRank) {
        this.reviewAnswerRank = reviewAnswerRank;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder reviewFeedback(String reviewFeedback) {
        this.reviewFeedback = reviewFeedback;
        return this;
    }

    public CodeReviewInterviewFixtureBuilder reportScore(Integer reportScore) {
        this.reportScore = reportScore;
        return this;
    }

    public CodeReviewInterview build() {
        return new CodeReviewInterview(
                interview != null ? interview : InterviewFixtureBuilder.codeReview().build(),
                problem != null ? problem : CodeReviewProblemFixtureBuilder.builder().build(),
                stage != null ? stage : CodeReviewStage.REVIEW,
                reviewSummary,
                reviewAnswerRank,
                reviewFeedback,
                reportScore
        );
    }
}
