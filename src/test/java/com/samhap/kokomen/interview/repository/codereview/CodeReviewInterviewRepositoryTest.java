package com.samhap.kokomen.interview.repository.codereview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewType;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.dto.CodeReviewInterviewListItem;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class CodeReviewInterviewRepositoryTest extends BaseTest {

    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private CodeReviewProblemRepository problemRepository;
    @Autowired
    private CodeReviewCorePointRepository corePointRepository;
    @Autowired
    private CodeReviewCommentRepository commentRepository;
    @Autowired
    private CodeReviewCorePointResultRepository corePointResultRepository;
    @Autowired
    private CodeReviewQuestionRepository questionRepository;
    @Autowired
    private CodeReviewAnswerRepository answerRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private CodeReviewProblemTestSupport problemTestSupport;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;

    @Test
    void 문제를_코드와_함께_저장하고_난이도와_상태로_찾는다() {
        // given
        CodeReviewProblem active = problemTestSupport.saveProblem();
        problemTestSupport.saveProblem(
                CodeReviewProblemFixtureBuilder.builder().state(CodeReviewProblemState.INACTIVE));

        // when
        List<CodeReviewProblem> found = problemRepository.findByDifficultyAndState(CodeReviewDifficulty.BASIC,
                CodeReviewProblemState.ACTIVE);

        // then
        assertThat(found).singleElement().satisfies(problem -> assertAll(
                () -> assertThat(problem.getId()).isEqualTo(active.getId()),
                () -> assertThat(problem.getTitle()).isEqualTo(CodeReviewSeedProblem.TITLE),
                () -> assertThat(problem.getFileName()).isEqualTo(CodeReviewSeedProblem.FILE_NAME),
                () -> assertThat(problem.getLanguage()).isEqualTo(CodeReviewLanguage.JAVA),
                () -> assertThat(problem.getSourceCode()).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE),
                () -> assertThat(problem.getDescription()).isEqualTo(CodeReviewSeedProblem.DESCRIPTION),
                () -> assertThat(problem.getDifficultyComment()).isEqualTo(CodeReviewSeedProblem.DIFFICULTY_COMMENT)
        ));
    }

    @Test
    void 핵심_포인트를_번호_순으로_찾고_줄_범위가_없는_포인트도_읽는다() {
        // given
        CodeReviewProblem problem = problemRepository.save(CodeReviewProblemFixtureBuilder.builder().build());
        corePointRepository.save(new CodeReviewCorePoint(problem, 2, CodeReviewCorePointKind.IMPROVEMENT,
                "줄에 묶기 어려운 개선점", null, null));
        corePointRepository.save(new CodeReviewCorePoint(problem, 1, CodeReviewCorePointKind.BUG, "버그", 3, 5));

        // when
        List<CodeReviewCorePoint> points = corePointRepository.findByProblemOrderByPointNoAsc(problem);

        // then
        assertThat(points)
                .extracting(CodeReviewCorePoint::getPointNo, CodeReviewCorePoint::getKind,
                        CodeReviewCorePoint::getStartLine, CodeReviewCorePoint::getEndLine)
                .containsExactly(tuple(1, CodeReviewCorePointKind.BUG, 3, 5),
                        tuple(2, CodeReviewCorePointKind.IMPROVEMENT, null, null));
    }

    @Test
    void 코드_리뷰_면접을_interview와_함께_저장하고_조회한다() {
        // given
        Interview interview = saveInterview();
        CodeReviewProblem problem = problemTestSupport.saveProblem();
        CodeReviewInterview saved = codeReviewInterviewRepository.save(CodeReviewInterview.start(interview, problem));

        // when
        Optional<CodeReviewInterview> found = codeReviewInterviewRepository.findByInterviewId(interview.getId());
        Optional<CodeReviewInterview> notFound = codeReviewInterviewRepository.findByInterviewId(interview.getId() + 1);

        // then
        assertAll(
                () -> assertThat(found).isPresent(),
                () -> assertThat(found.get().getId()).isEqualTo(saved.getId()),
                () -> assertThat(found.get().getInterview().getInterviewType()).isEqualTo(InterviewType.CODE_REVIEW),
                () -> assertThat(found.get().getProblem().getId()).isEqualTo(problem.getId()),
                () -> assertThat(found.get().getStage()).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(found.get().getReviewSummary()).isNull(),
                () -> assertThat(found.get().getCreatedAt()).isNotNull(),
                () -> assertThat(notFound).isEmpty()
        );
    }

    @Test
    void 같은_면접으로_코드_리뷰_면접을_두_번_저장하면_유니크_제약이_막는다() {
        // given
        Interview interview = saveInterview();
        CodeReviewProblem problem = problemTestSupport.saveProblem();
        codeReviewInterviewRepository.save(CodeReviewInterview.start(interview, problem));

        // when & then
        assertThatThrownBy(() -> codeReviewInterviewRepository.save(CodeReviewInterview.start(interview, problem)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_code_review_interview_interview_id");
    }

    @Test
    void 리포트_점수_CHECK_제약이_0에서_100_밖의_값을_막는다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();

        // when & then
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE code_review_interview SET report_score = ? WHERE id = ?",
                101, codeReviewInterview.getId()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_code_review_interview_report_score");
    }

    @Test
    void 코멘트는_시작_줄_다음_번호_순으로_읽고_면접의_문제를_함께_남긴다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        commentRepository.saveAll(List.of(
                new CodeReviewComment(codeReviewInterview, 1, 41, 45, "쿠폰"),
                new CodeReviewComment(codeReviewInterview, 2, 23, 23, "트랜잭션"),
                new CodeReviewComment(codeReviewInterview, 3, 23, 30, "같은 시작 줄")));

        // when
        List<CodeReviewComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);

        // then
        assertAll(
                () -> assertThat(comments).extracting(CodeReviewComment::getCommentNo).containsExactly(2, 3, 1),
                () -> assertThat(jdbcTemplate.queryForList(
                        "SELECT DISTINCT problem_id FROM code_review_comment", Long.class))
                        .containsExactly(codeReviewInterview.getProblem().getId())
        );
    }

    // Hibernate는 flush 때 INSERT를 DELETE보다 먼저 보낸다. 다시 낸 리뷰가 같은 번호를 쓰므로 일괄 DELETE가 바로 나가야 한다.
    @Test
    void 한_트랜잭션에서_코멘트를_지우고_같은_번호로_다시_저장한다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        commentRepository.saveAll(List.of(
                new CodeReviewComment(codeReviewInterview, 1, 1, 1, "처음 낸 코멘트 1"),
                new CodeReviewComment(codeReviewInterview, 2, 2, 2, "처음 낸 코멘트 2")));

        // when
        transactionTemplate.executeWithoutResult(status -> {
            CodeReviewInterview reloaded = codeReviewInterviewRepository.findById(codeReviewInterview.getId())
                    .orElseThrow();
            commentRepository.deleteByCodeReviewInterview(reloaded);
            commentRepository.save(new CodeReviewComment(reloaded, 1, 5, 6, "다시 낸 코멘트"));
        });

        // then
        assertThat(commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview))
                .extracting(CodeReviewComment::getCommentNo, CodeReviewComment::getBody)
                .containsExactly(tuple(1, "다시 낸 코멘트"));
    }

    @Test
    void 같은_면접에_같은_번호의_코멘트는_유니크_제약이_막는다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        commentRepository.save(new CodeReviewComment(codeReviewInterview, 1, 1, 1, "코멘트"));

        // when & then
        assertThatThrownBy(() -> commentRepository.save(new CodeReviewComment(codeReviewInterview, 1, 2, 2, "중복")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_code_review_comment_no");
    }

    @Test
    void 코멘트_CHECK_제약이_번호와_줄_범위를_막는다() {
        // given
        CodeReviewComment comment = commentRepository.save(
                new CodeReviewComment(saveCodeReviewInterview(), 1, 1, 1, "코멘트"));

        // when & then
        assertAll(
                () -> assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE code_review_comment SET comment_no = 31 WHERE id = ?", comment.getId()))
                        .isInstanceOf(DataAccessException.class)
                        .hasMessageContaining("chk_code_review_comment_no"),
                () -> assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE code_review_comment SET start_line = 3, end_line = 2 WHERE id = ?", comment.getId()))
                        .isInstanceOf(DataAccessException.class)
                        .hasMessageContaining("chk_code_review_comment_lines")
        );
    }

    @Test
    void 판정한_코멘트의_핵심_포인트_번호를_JSON_배열로_저장하고_읽는다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        CodeReviewComment matched = new CodeReviewComment(codeReviewInterview, 1, 23, 45, "트랜잭션과 쿠폰");
        matched.evaluate(CodeReviewCommentVerdict.MATCHED, List.of(1, 3), "두 핵심 포인트를 짚었어요.");
        CodeReviewComment minor = new CodeReviewComment(codeReviewInterview, 2, 24, 24, "변수 이름");
        minor.evaluate(CodeReviewCommentVerdict.MINOR, List.of(), "취향 차이에 가까워요.");
        commentRepository.saveAll(List.of(matched, minor));

        // when
        List<CodeReviewComment> reloaded =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);

        // then
        assertAll(
                () -> assertThat(reloaded)
                        .extracting(CodeReviewComment::getVerdict, CodeReviewComment::getMatchedPointNos)
                        .containsExactly(tuple(CodeReviewCommentVerdict.MATCHED, List.of(1, 3)),
                                tuple(CodeReviewCommentVerdict.MINOR, List.of())),
                () -> assertThat(jdbcTemplate.queryForList(
                        "SELECT CAST(matched_point_nos AS CHAR) FROM code_review_comment ORDER BY comment_no",
                        String.class)).containsExactly("[1, 3]", "[]")
        );
    }

    @Test
    void 핵심_포인트_결과는_면접과_포인트마다_하나다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        CodeReviewCorePoint point = corePointRepository.findByProblemOrderByPointNoAsc(
                codeReviewInterview.getProblem()).get(0);
        corePointResultRepository.save(new CodeReviewCorePointResult(codeReviewInterview, point, true));

        // when & then
        assertAll(
                () -> assertThat(corePointResultRepository.findByCodeReviewInterview(codeReviewInterview))
                        .extracting(result -> result.getCorePoint().getId(), CodeReviewCorePointResult::isFound)
                        .containsExactly(tuple(point.getId(), true)),
                () -> assertThatThrownBy(() -> corePointResultRepository.save(
                        new CodeReviewCorePointResult(codeReviewInterview, point, false)))
                        .isInstanceOf(DataIntegrityViolationException.class)
                        .hasMessageContaining("uk_code_review_core_point_result_point")
        );
    }

    @Test
    void 꼬리질문을_순번으로_찾고_같은_순번은_유니크_제약이_막는다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        questionRepository.save(new CodeReviewQuestion(codeReviewInterview, 2, "두 번째 질문"));
        questionRepository.save(new CodeReviewQuestion(codeReviewInterview, 1, "첫 질문"));

        // when & then
        assertAll(
                () -> assertThat(
                        questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(codeReviewInterview))
                        .extracting(CodeReviewQuestion::getQuestionOrder).containsExactly(1, 2),
                () -> assertThat(questionRepository.findByCodeReviewInterviewAndQuestionOrder(codeReviewInterview, 2))
                        .get().extracting(CodeReviewQuestion::getContent).isEqualTo("두 번째 질문"),
                () -> assertThat(questionRepository.findByCodeReviewInterviewAndQuestionOrder(codeReviewInterview, 3))
                        .isEmpty(),
                () -> assertThatThrownBy(() -> questionRepository.save(
                        new CodeReviewQuestion(codeReviewInterview, 1, "중복")))
                        .isInstanceOf(DataIntegrityViolationException.class)
                        .hasMessageContaining("uk_code_review_question_order")
        );
    }

    @Test
    void 질문으로_답변을_찾고_질문당_답변은_하나다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        CodeReviewQuestion first = questionRepository.save(new CodeReviewQuestion(codeReviewInterview, 1, "첫 질문"));
        CodeReviewQuestion second = questionRepository.save(new CodeReviewQuestion(codeReviewInterview, 2, "질문"));
        answerRepository.save(new CodeReviewAnswer(first, "답변", AnswerRank.B, "피드백"));

        // when & then
        assertAll(
                () -> assertThat(answerRepository.findByQuestionIn(List.of(first, second)))
                        .extracting(answer -> answer.getQuestion().getId()).containsExactly(first.getId()),
                () -> assertThat(answerRepository.findByQuestion(first)).isPresent(),
                () -> assertThat(answerRepository.findByQuestion(second)).isEmpty(),
                () -> assertThatThrownBy(() -> answerRepository.save(
                        new CodeReviewAnswer(first, "다시", AnswerRank.A, "피드백")))
                        .isInstanceOf(DataIntegrityViolationException.class)
                        .hasMessageContaining("uk_code_review_answer_question_id")
        );
    }

    @Test
    void enum_컬럼은_VARCHAR_20이고_코드와_본문은_받은_그대로_저장한다() {
        // given
        CodeReviewInterview codeReviewInterview = saveCodeReviewInterview();
        commentRepository.save(new CodeReviewComment(codeReviewInterview, 1, 1, 1, "  앞뒤 공백 😀  "));

        // when
        String verdictType = jdbcTemplate.queryForObject("""
                SELECT COLUMN_TYPE FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'code_review_comment' AND COLUMN_NAME = 'verdict'
                """, String.class);
        String body = jdbcTemplate.queryForObject("SELECT body FROM code_review_comment", String.class);
        String sourceCode = jdbcTemplate.queryForObject("SELECT source_code FROM code_review_problem", String.class);

        // then
        assertAll(
                () -> assertThat(verdictType).isEqualTo("varchar(20)"),
                () -> assertThat(body).isEqualTo("  앞뒤 공백 😀  "),
                () -> assertThat(sourceCode).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE)
        );
    }

    private Interview saveInterview() {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        return interviewRepository.save(InterviewFixtureBuilder.codeReview().member(member).build());
    }

    private CodeReviewInterview saveCodeReviewInterview() {
        return codeReviewInterviewRepository.save(CodeReviewInterview.start(saveInterview(),
                problemTestSupport.saveProblem()));
    }

    // 기존 면접 목록의 코드 리뷰 행에 쓰는 값. 답변 수는 저장된 꼬리질문 답변 수이고, 평가가 끝난 리뷰(FOLLOW_UP)는 서비스가 1을 더한다.
    @Test
    void 목록_행은_면접별_문제_제목과_단계와_저장된_답변_수를_한_번에_읽는다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        CodeReviewInterview reviewing = interviewTestSupport.saveSubmittedReview(member);
        CodeReviewInterview followUp = interviewTestSupport.saveEvaluatedReview(member, 2);
        CodeReviewInterview finished = interviewTestSupport.saveFinished(member);
        CodeReviewInterview other = interviewTestSupport.saveEvaluatedReview(member, 1);
        Interview systemDesign = interviewRepository.save(InterviewFixtureBuilder.systemDesign().member(member)
                .build());

        // when
        List<CodeReviewInterviewListItem> items = codeReviewInterviewRepository.findListItemsByInterviewIdIn(List.of(
                reviewing.getInterview().getId(), followUp.getInterview().getId(), finished.getInterview().getId(),
                systemDesign.getId()));

        // then
        assertThat(items).containsExactlyInAnyOrder(
                new CodeReviewInterviewListItem(reviewing.getInterview().getId(), CodeReviewSeedProblem.TITLE,
                        CodeReviewStage.REVIEW, 0L),
                new CodeReviewInterviewListItem(followUp.getInterview().getId(), CodeReviewSeedProblem.TITLE,
                        CodeReviewStage.FOLLOW_UP, 2L),
                new CodeReviewInterviewListItem(finished.getInterview().getId(), CodeReviewSeedProblem.TITLE,
                        CodeReviewStage.FOLLOW_UP, 3L));
        assertThat(other.getInterview().getId()).isNotIn(items.stream()
                .map(CodeReviewInterviewListItem::interviewId)
                .toList());
    }
}
