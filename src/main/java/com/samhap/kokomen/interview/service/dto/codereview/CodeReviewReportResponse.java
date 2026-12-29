package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.member.domain.Member;
import java.util.List;

/**
 * 끝난 코드 리뷰 면접의 리포트(목의 리포트와 같은 모양). totalScore는 리포트 점수(0~100)이고 랭킹에 더한 등급 점수 합과 다르다.
 * userCurScore·userPrevScore는 면접자의 랭킹 점수로, 기존 면접 결과와 같은 계산이다. 순위 필드(user_cur_rank, user_prev_rank)는 두지
 * 않는다(결정 3).
 *
 * @param commentEvaluations review.comments와 같은 순서
 * @param feedbacks          꼬리질문 순번 순서
 */
public record CodeReviewReportResponse(
        Long interviewId,
        CodeReviewDifficulty difficulty,
        CodeReviewProblemResponse problem,
        Integer totalScore,
        String totalFeedback,
        String difficultyComment,
        CodeReviewReportReviewResponse review,
        List<CodeReviewCorePointResponse> corePoints,
        List<CodeReviewCommentEvaluationResponse> commentEvaluations,
        int coreFoundCount,
        int coreTotalCount,
        int extraValidCount,
        List<CodeReviewFeedbackResponse> feedbacks,
        Integer userCurScore,
        Integer userPrevScore
) {

    /**
     * 회원 점수는 요청한 회원이 아니라 면접자(interview.member)에게서 읽는다.
     *
     * @param corePoints 문제의 핵심 포인트 번호 순서
     * @param comments   판정이 저장된 코멘트(시작 줄, 그다음 번호 순서)
     */
    public static CodeReviewReportResponse of(CodeReviewInterview codeReviewInterview,
                                              List<CodeReviewCorePointResponse> corePoints,
                                              List<CodeReviewComment> comments,
                                              List<CodeReviewFeedbackResponse> feedbacks) {
        Interview interview = codeReviewInterview.getInterview();
        CodeReviewProblem problem = codeReviewInterview.getProblem();
        Member interviewee = interview.getMember();
        return new CodeReviewReportResponse(
                interview.getId(),
                problem.getDifficulty(),
                CodeReviewProblemResponse.from(problem),
                codeReviewInterview.getReportScore(),
                interview.getTotalFeedback(),
                problem.getDifficultyComment(),
                CodeReviewReportReviewResponse.of(codeReviewInterview, comments),
                corePoints,
                comments.stream()
                        .map(CodeReviewCommentEvaluationResponse::from)
                        .toList(),
                Math.toIntExact(corePoints.stream()
                        .filter(CodeReviewCorePointResponse::isFound)
                        .count()),
                corePoints.size(),
                Math.toIntExact(comments.stream()
                        .filter(comment -> comment.getVerdict() == CodeReviewCommentVerdict.VALID_EXTRA)
                        .count()),
                feedbacks,
                interviewee.getScore(),
                interviewee.getScore() - interview.getTotalScore()
        );
    }
}
