package com.samhap.kokomen.interview.service.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewCommentEvaluationResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewCommentResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewCorePointResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewFeedbackResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewLineRangeResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewProblemResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewReportResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewReportReviewResponse;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.Arrays;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CodeReviewReportServiceTest extends BaseTest {

    @Autowired
    private CodeReviewReportService reportService;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewCommentRepository commentRepository;
    @Autowired
    private CodeReviewCorePointResultRepository corePointResultRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    // 리포트 점수 = round(100 × (0.5 × 2/3 + 0.5 × (B 0.75 + C 0.5 × 3) / 4)) = round(33.33 + 28.13) = 61
    @Test
    void 끝난_면접의_리포트는_저장된_값을_조립한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when
        CodeReviewReportResponse report = reportService.findReport(interviewId, member.getId());

        // then
        assertAll(
                () -> assertThat(report.interviewId()).isEqualTo(interviewId),
                () -> assertThat(report.difficulty()).isEqualTo(CodeReviewDifficulty.BASIC),
                () -> assertThat(report.problem()).isEqualTo(new CodeReviewProblemResponse(CodeReviewSeedProblem.TITLE,
                        CodeReviewSeedProblem.DESCRIPTION, CodeReviewSeedProblem.FILE_NAME, CodeReviewLanguage.JAVA,
                        CodeReviewSeedProblem.SOURCE_CODE)),
                () -> assertThat(report.totalScore()).isEqualTo(61),
                () -> assertThat(report.totalFeedback()).isEqualTo(CodeReviewInterviewTestSupport.TOTAL_FEEDBACK),
                () -> assertThat(report.difficultyComment()).isEqualTo(CodeReviewSeedProblem.DIFFICULTY_COMMENT),
                () -> assertThat(report.review()).isEqualTo(new CodeReviewReportReviewResponse(List.of(
                        comment(2), comment(3), comment(4), comment(1), comment(5)),
                        CodeReviewInterviewTestSupport.REVIEW_SUMMARY, AnswerRank.B,
                        CodeReviewInterviewTestSupport.REVIEW_FEEDBACK)),
                () -> assertThat(report.corePoints()).containsExactly(
                        new CodeReviewCorePointResponse(1, CodeReviewCorePointKind.BUG,
                                new CodeReviewLineRangeResponse(23, 23), corePointDescription(1), true, List.of(2)),
                        new CodeReviewCorePointResponse(2, CodeReviewCorePointKind.BUG,
                                new CodeReviewLineRangeResponse(30, 34), corePointDescription(2), false, List.of()),
                        new CodeReviewCorePointResponse(3, CodeReviewCorePointKind.BUG,
                                new CodeReviewLineRangeResponse(41, 45), corePointDescription(3), true, List.of(1))),
                () -> assertThat(report.commentEvaluations()).containsExactly(evaluation(2), evaluation(3),
                        evaluation(4), evaluation(1), evaluation(5)),
                () -> assertThat(report.coreFoundCount()).isEqualTo(2),
                () -> assertThat(report.coreTotalCount()).isEqualTo(3),
                () -> assertThat(report.extraValidCount()).isEqualTo(1),
                () -> assertThat(report.feedbacks()).containsExactly(feedback(1), feedback(2), feedback(3)),
                () -> assertThat(report.userCurScore()).isEqualTo(CodeReviewInterviewTestSupport.FINISHED_TOTAL_SCORE),
                () -> assertThat(report.userPrevScore()).isZero()
        );
    }

    @Test
    void 이전_점수는_지금_점수에서_이번_면접_점수를_뺀_값이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().score(100).build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();

        // when
        CodeReviewReportResponse report = reportService.findReport(interviewId, member.getId());

        // then
        assertAll(
                () -> assertThat(report.userCurScore()).isEqualTo(110),
                () -> assertThat(report.userPrevScore()).isEqualTo(100)
        );
    }

    // 총평에서만 짚은 핵심 포인트는 찾았지만 짚은 코멘트가 없다.
    @Test
    void 총평에서만_찾은_핵심_포인트는_찾음이고_짚은_코멘트가_없다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        CodeReviewInterview finished = interviewTestSupport.saveFinished(member);
        corePointResultRepository.findByCodeReviewInterview(finished).stream()
                .filter(result -> !result.isFound())
                .forEach(corePointResultRepository::delete);
        interviewTestSupport.saveCorePointResult(finished, 2, true);

        // when
        CodeReviewReportResponse report = reportService.findReport(finished.getInterview().getId(), member.getId());

        // then
        assertAll(
                () -> assertThat(report.corePoints().get(1).isFound()).isTrue(),
                () -> assertThat(report.corePoints().get(1).matchedCommentIds()).isEmpty(),
                () -> assertThat(report.coreFoundCount()).isEqualTo(3)
        );
    }

    @Test
    void 끝나지_않은_면접의_리포트는_409다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Long reviewingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> reportService.findReport(reviewingId, member.getId()))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("면접이 끝나야 리포트를 볼 수 있어요."),
                () -> assertThatThrownBy(() -> reportService.findReport(followUpId, member.getId()))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("면접이 끝나야 리포트를 볼 수 있어요.")
        );
    }

    @Test
    void 다른_회원의_리포트는_403이고_없거나_다른_유형의_면접은_404다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member other = memberRepository.save(MemberFixtureBuilder.builder().nickname("남").build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        Long systemDesignInterviewId = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member)
                .build()).getId();

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> reportService.findReport(interviewId, other.getId()))
                        .isInstanceOf(ForbiddenException.class),
                () -> assertThatThrownBy(() -> reportService.findReport(systemDesignInterviewId, member.getId()))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage("면접을 찾을 수 없어요."),
                () -> assertThatThrownBy(() -> reportService.findReport(Long.MAX_VALUE, member.getId()))
                        .isInstanceOf(NotFoundException.class)
                        .hasMessage("면접을 찾을 수 없어요.")
        );
    }

    // 끝난 면접은 핵심 포인트마다 결과가, 코멘트마다 판정이 있다. 빠진 값을 놓침이나 다른 판정으로 지어내지 않는다.
    @Test
    void 끝난_면접에_핵심_포인트_결과나_코멘트_판정이_빠졌으면_리포트를_만들지_않는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        CodeReviewInterview missingPoint = interviewTestSupport.saveFinished(member);
        corePointResultRepository.delete(corePointResultRepository.findByCodeReviewInterview(missingPoint).get(0));
        CodeReviewInterview missingVerdict = interviewTestSupport.saveFinished(member);
        interviewTestSupport.clearCommentVerdict(missingVerdict, 4);

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> reportService.findReport(missingPoint.getInterview().getId(),
                        member.getId()))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("핵심 포인트 결과가 없습니다"),
                () -> assertThatThrownBy(() -> reportService.findReport(missingVerdict.getInterview().getId(),
                        member.getId()))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("판정이 없는 코멘트")
        );
    }

    // 코드 리뷰 면접(면접·문제를 함께 읽는다)·핵심 포인트·결과·코멘트·질문·답변을 쿼리 한 번씩(6) 읽고, 면접자 행을 한 번 더 읽는다
    // (문장 7). 목록 원소마다 다시 읽으면(지연 로딩, 파생 쿼리, findById 모두) 수가 늘어난다.
    @Test
    void 리포트는_코드_리뷰_테이블을_한_번씩만_읽는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        Runnable findReport = () -> reportService.findReport(interviewId, member.getId());

        // when
        long codeReviewSelectCount = countCodeReviewSelects(findReport);
        long statementCount = countStatements(findReport);

        // then
        assertAll(
                () -> assertThat(codeReviewSelectCount).isEqualTo(6),
                () -> assertThat(statementCount).isEqualTo(7)
        );
    }

    private static CodeReviewCommentResponse comment(int commentNo) {
        return CodeReviewInterviewTestSupport.REVIEW_COMMENTS.stream()
                .filter(comment -> comment.commentNo() == commentNo)
                .map(comment -> new CodeReviewCommentResponse(comment.commentNo(), comment.startLine(),
                        comment.endLine(), comment.body()))
                .findFirst()
                .orElseThrow();
    }

    private static CodeReviewCommentEvaluationResponse evaluation(int commentNo) {
        CodeReviewInterviewTestSupport.Verdict verdict = CodeReviewInterviewTestSupport.REVIEW_VERDICTS.get(commentNo);
        return new CodeReviewCommentEvaluationResponse(commentNo, verdict.verdict(), verdict.matchedPointNos(),
                verdict.reason());
    }

    private static CodeReviewFeedbackResponse feedback(int questionOrder) {
        return new CodeReviewFeedbackResponse(questionOrder,
                CodeReviewInterviewTestSupport.QUESTIONS.get(questionOrder - 1),
                CodeReviewInterviewTestSupport.ANSWERS.get(questionOrder - 1),
                CodeReviewInterviewTestSupport.ANSWER_RANKS.get(questionOrder - 1),
                CodeReviewInterviewTestSupport.ANSWER_FEEDBACKS.get(questionOrder - 1));
    }

    private static String corePointDescription(int pointNo) {
        return CodeReviewSeedProblem.CORE_POINTS.get(pointNo - 1).description();
    }

    // 코드 리뷰 테이블을 읽은 SELECT 수. JPQL은 쿼리 문자열로, 파생 쿼리는 SQL 문자열로, 연관 지연 로딩은 엔티티 fetch로 센다.
    // 통계는 이 테스트 동안에만 켜고 끈다(SystemDesignReportServiceTest와 같은 방법).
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

    // action이 준비한 JDBC 문장 수. findById처럼 쿼리 통계에 남지 않는 조회도 센다. 통계는 SessionFactory 전체 값이라 그사이 다른
    // 스레드(스케줄러 등)가 낸 문장이 섞일 수 있어 두 번 재고 작은 값을 쓴다. 섞이면 수가 늘기만 한다.
    private long countStatements(Runnable action) {
        return Math.min(countStatementsOnce(action), countStatementsOnce(action));
    }

    private long countStatementsOnce(Runnable action) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            action.run();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
        long statementCount = statistics.getPrepareStatementCount();
        statistics.clear();
        return statementCount;
    }
}
