package com.samhap.kokomen.global.fixture.codereview;

import static com.samhap.kokomen.answer.domain.AnswerRank.B;
import static com.samhap.kokomen.answer.domain.AnswerRank.C;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewReportScore;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewAnswerRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.member.service.MemberService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 코드 리뷰 면접을 진행 상태별로 저장한다. 문제는 {@link CodeReviewProblemTestSupport}의 시드 문제(핵심 포인트 3개)다.
 * MySQLDatabaseCleaner가 매 테스트 전에 모든 테이블을 TRUNCATE하므로 테스트가 이것으로 만든다.
 *
 * <p>리뷰·답변 입력은 목 계약 원본(codereview/mock-contract)을 만든 입력과 같고, 판정은 목이 줄 범위 겹침으로 흉내 낸 판정과 같다.
 * 그래서 이 데이터로 만든 응답은 목 응답과 판정·등급·개수까지 같다.
 */
@Component
public class CodeReviewInterviewTestSupport {

    // 제출 순서. 41~45 쿠폰(핵심 3), 23 트랜잭션(핵심 1), 28 get()(유효 추가), 37 주문 시점 가격(틀림), 49~53 상수(사소)
    public static final List<Comment> REVIEW_COMMENTS = List.of(
            new Comment(1, 41, 45, "쿠폰이 주문한 회원의 것인지, 이미 쓴 쿠폰인지 확인하지 않아요."),
            new Comment(2, 23, 23, "트랜잭션이 없어서 주문 저장에 실패해도 줄인 재고와 쓴 쿠폰이 되돌아가지 않아요."),
            new Comment(3, 28, 28, "없는 상품이면 get()에서 NoSuchElementException이 나서 500이 돼요."),
            new Comment(4, 37, 37, "주문 시점의 가격을 OrderItem에 저장하면 나중에 가격이 바뀌었을 때 틀려요."),
            new Comment(5, 49, 53, "50000과 3000은 상수로 빼 주세요."));
    public static final String REVIEW_SUMMARY = "트랜잭션과 쿠폰 검증을 중심으로 봤어요.";
    // 코멘트 번호 → 판정. 핵심 포인트 2(동시성)는 아무도 짚지 않았다.
    public static final Map<Integer, Verdict> REVIEW_VERDICTS = Map.of(
            1, new Verdict(CodeReviewCommentVerdict.MATCHED, List.of(3), "쿠폰 소유자와 사용 여부 확인이 빠진 것을 짚었어요."),
            2, new Verdict(CodeReviewCommentVerdict.MATCHED, List.of(1), "실패 시 재고와 쿠폰이 되돌아가지 않는 문제를 짚었어요."),
            3, new Verdict(CodeReviewCommentVerdict.VALID_EXTRA, List.of(), "없는 상품이면 500이 나 안내 문구를 보여 주지 못해요."),
            4, new Verdict(CodeReviewCommentVerdict.INVALID, List.of(), "주문 시점의 가격을 남기는 것은 일반적인 설계예요."),
            5, new Verdict(CodeReviewCommentVerdict.MINOR, List.of(), "동작에는 영향이 없는 정리 수준이에요."));
    public static final List<Boolean> FOUND_BY_POINT = List.of(true, false, true);
    public static final AnswerRank REVIEW_RANK = B;
    public static final String REVIEW_FEEDBACK = "트랜잭션과 쿠폰 검증을 줄과 함께 정확히 짚었어요. 주문 시점 가격을 남기는 것은 문제가 아니에요. "
            + "요구사항의 재고 문장과 코드를 다시 맞춰 보세요.";
    public static final List<String> QUESTIONS = List.of(
            "같은 상품을 두 사람이 동시에 마지막 1개를 주문하면 어떻게 되나요?",
            "쿠폰을 적용하는 부분에서, 이 요청을 보낸 회원과 쿠폰 사이의 관계는 어떻게 확인되고 있나요?",
            "23줄에 트랜잭션을 붙이면 저장에 실패했을 때 재고가 정말 되돌아갈까요? 메서드 끝부분까지 같이 봐 주세요.");
    public static final List<String> ANSWERS = List.of(
            "두 요청이 동시에 30줄의 재고 검사를 통과하면 둘 다 재고를 줄여서 마지막 1개를 두 번 팔 수 있어요. 비관적 락이나 조건부 UPDATE로 막겠어요.",
            "쿠폰을 찾은 뒤 회원 id와 쿠폰 소유자를 비교하고, 이미 쓴 쿠폰이면 예외를 던지겠어요.",
            "catch에서 예외를 삼키고 null을 돌려주면 트랜잭션이 롤백되지 않아요. 예외를 그대로 던지겠어요.");
    public static final List<AnswerRank> ANSWER_RANKS = List.of(C, C, C);
    public static final List<String> ANSWER_FEEDBACKS = List.of(
            "두 요청이 같은 재고를 읽는 경로를 짚었어요. 락을 거는 범위를 함께 설명하면 더 좋아요.",
            "소유자 확인 방법은 맞아요. 사용 여부를 바꾸는 시점도 함께 보세요.",
            "예외를 삼키면 롤백되지 않는다는 점을 정확히 짚었어요.");
    public static final String TOTAL_FEEDBACK = "트랜잭션과 쿠폰 검증을 정확히 짚었고 꼬리질문에서도 근거를 들어 답했어요. "
            + "동시에 들어오는 요청을 따라가 보는 연습을 해 보세요.";
    // 리뷰 B(10) + 답변 C(0) 3개
    public static final int FINISHED_TOTAL_SCORE = 10;

    private static final int OTHER_MEMBER_INTERVIEW_COUNT = 4;

    private final CodeReviewProblemTestSupport problemTestSupport;
    private final MemberRepository memberRepository;
    private final InterviewRepository interviewRepository;
    private final CodeReviewInterviewRepository codeReviewInterviewRepository;
    private final CodeReviewCorePointRepository corePointRepository;
    private final CodeReviewCommentRepository commentRepository;
    private final CodeReviewCorePointResultRepository corePointResultRepository;
    private final CodeReviewQuestionRepository questionRepository;
    private final CodeReviewAnswerRepository answerRepository;
    private final MemberService memberService;
    private final TransactionTemplate transactionTemplate;
    private final JdbcTemplate jdbcTemplate;

    public CodeReviewInterviewTestSupport(CodeReviewProblemTestSupport problemTestSupport,
                                          MemberRepository memberRepository,
                                          InterviewRepository interviewRepository,
                                          CodeReviewInterviewRepository codeReviewInterviewRepository,
                                          CodeReviewCorePointRepository corePointRepository,
                                          CodeReviewCommentRepository commentRepository,
                                          CodeReviewCorePointResultRepository corePointResultRepository,
                                          CodeReviewQuestionRepository questionRepository,
                                          CodeReviewAnswerRepository answerRepository,
                                          MemberService memberService,
                                          TransactionTemplate transactionTemplate,
                                          JdbcTemplate jdbcTemplate) {
        this.problemTestSupport = problemTestSupport;
        this.memberRepository = memberRepository;
        this.interviewRepository = interviewRepository;
        this.codeReviewInterviewRepository = codeReviewInterviewRepository;
        this.corePointRepository = corePointRepository;
        this.commentRepository = commentRepository;
        this.corePointResultRepository = corePointResultRepository;
        this.questionRepository = questionRepository;
        this.answerRepository = answerRepository;
        this.memberService = memberService;
        this.transactionTemplate = transactionTemplate;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * TRUNCATE로 테이블마다 id가 1부터 다시 시작해도 값이 우연히 같아지지 않게 다른 회원의 기록을 먼저 둔다. 면접
     * {@value #OTHER_MEMBER_INTERVIEW_COUNT}개가 있어 뒤에 만드는 면접의 id는 질문 순번(1~3)·코멘트 번호와 다르고, 질문 2개가 있어
     * 뒤에 만드는 질문의 PK는 순번과 다르다(순번 대신 PK로 찾는 실수가 드러난다).
     */
    public void saveOtherMemberRecords() {
        Member otherMember = memberRepository.save(MemberFixtureBuilder.builder().nickname("다른회원").build());
        // 시작 API가 고르는 ACTIVE 문제에 섞이지 않게 INACTIVE 문제로 둔다.
        CodeReviewProblem inactiveProblem = problemTestSupport.saveProblem(
                CodeReviewProblemFixtureBuilder.builder().state(CodeReviewProblemState.INACTIVE));
        CodeReviewInterview other = null;
        for (int count = 0; count < OTHER_MEMBER_INTERVIEW_COUNT; count++) {
            other = saveInterview(otherMember, inactiveProblem);
        }
        saveSubmittedComments(other);
        questionRepository.save(new CodeReviewQuestion(other, 1, "다른 회원의 질문 1"));
        questionRepository.save(new CodeReviewQuestion(other, 2, "다른 회원의 질문 2"));
    }

    public CodeReviewInterview saveInterview(Member member) {
        return saveInterview(member, problemTestSupport.saveProblem());
    }

    public CodeReviewInterview saveInterview(Member member, CodeReviewProblem problem) {
        Interview interview = interviewRepository.save(InterviewFixtureBuilder.codeReview().member(member).build());
        return codeReviewInterviewRepository.save(CodeReviewInterview.start(interview, problem));
    }

    /**
     * 리뷰 제출본(총평과 코멘트 5개)이 있고 평가는 없는 면접. 평가 중인지 실패했는지는 Redis 상태가 정한다.
     */
    public CodeReviewInterview saveSubmittedReview(Member member) {
        return saveSubmittedReview(member, REVIEW_SUMMARY);
    }

    public CodeReviewInterview saveSubmittedReview(Member member, String summary) {
        CodeReviewInterview codeReviewInterview = saveInterview(member);
        codeReviewInterview.submitReview(summary);
        CodeReviewInterview saved = codeReviewInterviewRepository.save(codeReviewInterview);
        saveSubmittedComments(saved);
        return saved;
    }

    /**
     * 리뷰 평가가 끝난 면접. 1번부터 answerCount번까지 꼬리질문에 답했고, 3개 모두 답했으면 면접이 끝났다(리포트 점수, 종합 피드백,
     * 등급 점수 합을 저장하고 회원 점수에 더한다). 3개보다 적으면 그다음 질문이 지금 질문이다.
     */
    public CodeReviewInterview saveEvaluatedReview(Member member, int answerCount) {
        CodeReviewInterview codeReviewInterview = saveSubmittedReview(member);
        List<CodeReviewComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);
        for (CodeReviewComment comment : comments) {
            Verdict verdict = REVIEW_VERDICTS.get(comment.getCommentNo());
            comment.evaluate(verdict.verdict(), verdict.matchedPointNos(), verdict.reason());
        }
        commentRepository.saveAll(comments);
        List<CodeReviewCorePoint> points =
                corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem());
        for (int index = 0; index < points.size(); index++) {
            corePointResultRepository.save(new CodeReviewCorePointResult(codeReviewInterview, points.get(index),
                    FOUND_BY_POINT.get(index)));
        }
        codeReviewInterview.completeReview(REVIEW_RANK, REVIEW_FEEDBACK);
        CodeReviewInterview saved = codeReviewInterviewRepository.save(codeReviewInterview);
        int questionCount = Math.min(answerCount + 1, CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT);
        for (int order = 1; order <= questionCount; order++) {
            CodeReviewQuestion question = questionRepository.save(new CodeReviewQuestion(saved, order,
                    QUESTIONS.get(order - 1)));
            if (order <= answerCount) {
                answerRepository.save(new CodeReviewAnswer(question, ANSWERS.get(order - 1),
                        ANSWER_RANKS.get(order - 1), ANSWER_FEEDBACKS.get(order - 1)));
            }
        }
        if (answerCount == CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT) {
            return finish(saved, member);
        }
        return saved;
    }

    public CodeReviewInterview saveFinished(Member member) {
        return saveEvaluatedReview(member, CodeReviewInterview.FOLLOW_UP_QUESTION_COUNT);
    }

    private CodeReviewInterview finish(CodeReviewInterview codeReviewInterview, Member member) {
        List<AnswerRank> ranks = new ArrayList<>(List.of(REVIEW_RANK));
        ranks.addAll(ANSWER_RANKS);
        int foundCount = Math.toIntExact(FOUND_BY_POINT.stream().filter(Boolean::booleanValue).count());
        codeReviewInterview.finish(CodeReviewReportScore.calculate(foundCount, FOUND_BY_POINT.size(), ranks));
        // merge로 돌려받은 행의 interview는 지연 로딩 프록시라 다시 읽는다.
        Interview interview = interviewRepository.findById(codeReviewInterview.getInterview().getId()).orElseThrow();
        interview.evaluate(TOTAL_FEEDBACK, FINISHED_TOTAL_SCORE);
        interviewRepository.save(interview);
        // 서비스와 같이 점수 컬럼만 바꾸는 UPDATE로 더한다(MANDATORY라 트랜잭션 안에서 부른다).
        transactionTemplate.executeWithoutResult(
                status -> memberService.addScore(member.getId(), FINISHED_TOTAL_SCORE));
        return codeReviewInterviewRepository.save(codeReviewInterview);
    }

    /**
     * 핵심 포인트 결과 한 줄을 둔다. 리포트 테스트가 총평에서만 찾은 포인트처럼 짚은 코멘트 없이 찾은 결과를 만들 때 쓴다.
     */
    public void saveCorePointResult(CodeReviewInterview codeReviewInterview, int pointNo, boolean found) {
        CodeReviewCorePoint point = corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem())
                .stream()
                .filter(corePoint -> corePoint.getPointNo() == pointNo)
                .findFirst()
                .orElseThrow();
        corePointResultRepository.save(new CodeReviewCorePointResult(codeReviewInterview, point, found));
    }

    /**
     * 코멘트 하나의 판정을 평가 전 상태(NULL)로 되돌린다. 엔티티에는 판정을 지우는 메서드가 없어 SQL로 바꾼다.
     */
    public void clearCommentVerdict(CodeReviewInterview codeReviewInterview, int commentNo) {
        jdbcTemplate.update("UPDATE code_review_comment SET verdict = NULL, reason = NULL, matched_point_nos = NULL "
                + "WHERE code_review_interview_id = ? AND comment_no = ?", codeReviewInterview.getId(), commentNo);
    }

    private void saveSubmittedComments(CodeReviewInterview codeReviewInterview) {
        commentRepository.saveAll(REVIEW_COMMENTS.stream()
                .map(comment -> new CodeReviewComment(codeReviewInterview, comment.commentNo(), comment.startLine(),
                        comment.endLine(), comment.body()))
                .toList());
    }

    /**
     * 끝난 면접을 이 회원의 기존 종료 면접 기록 없이 만든다. 목록·랭킹 테스트에서 면접 상태만 필요할 때 쓴다.
     */
    public Interview saveFinishedInterviewRowOnly(Member member, int totalScore) {
        return interviewRepository.save(InterviewFixtureBuilder.codeReview()
                .member(member)
                .interviewState(InterviewState.FINISHED)
                .totalFeedback(TOTAL_FEEDBACK)
                .totalScore(totalScore)
                .finishedAt(LocalDateTime.now())
                .build());
    }

    public record Verdict(
            CodeReviewCommentVerdict verdict,
            List<Integer> matchedPointNos,
            String reason
    ) {
    }
}
