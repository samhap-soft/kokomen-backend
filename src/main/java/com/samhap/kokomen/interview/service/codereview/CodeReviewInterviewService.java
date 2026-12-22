package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.INTERVIEW_NOT_FOUND;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.NOT_OWNER;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.PROBLEM_UNAVAILABLE;

import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewAnswerRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewProblemRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewInterviewStartResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewQuestionAndAnswerResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewReviewResponse;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.service.MemberService;
import com.samhap.kokomen.token.service.TokenFacadeService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 코드 리뷰 면접의 시작, 소유자 확인, 면접 조회(새로고침 복원). 리뷰와 답변의 제출·저장은 CodeReviewReviewService·CodeReviewAnswerService가
 * 한다.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class CodeReviewInterviewService {

    private static final CodeReviewDifficulty START_DIFFICULTY = CodeReviewDifficulty.BASIC;
    private static final String NO_PROCEED_STATE = "NONE";
    private static final String PENDING = InterviewProceedState.LLM_PENDING.name();
    private static final String FAILED = InterviewProceedState.LLM_FAILED.name();
    private static final int SUBMITTED_REVIEW_COUNT = 1;

    private final TokenFacadeService tokenFacadeService;
    private final MemberService memberService;
    private final InterviewRepository interviewRepository;
    private final CodeReviewInterviewRepository codeReviewInterviewRepository;
    private final CodeReviewProblemRepository problemRepository;
    private final CodeReviewCorePointRepository corePointRepository;
    private final CodeReviewCommentRepository commentRepository;
    private final CodeReviewQuestionRepository questionRepository;
    private final CodeReviewAnswerRepository answerRepository;
    private final CodeReviewProceedStateStore stateStore;

    /**
     * 리뷰 1번과 꼬리질문 3개를 모두 낼 토큰(TEXT 4개)이 있는지만 확인하고 차감하지 않는다. 토큰은 리뷰 평가와 답변 채점이 저장될 때마다 1개씩
     * 차감한다. 출제할 문제가 없거나 문제 데이터가 어긋났으면 500이 아니라 안내 문구의 400이다(기획안 5.1).
     */
    @Transactional
    public CodeReviewInterviewStartResponse start(Long memberId) {
        tokenFacadeService.validateEnoughTokens(memberId,
                InterviewMode.TEXT.calculateRequiredTokenCountToStart(CodeReviewInterview.MAX_QUESTION_COUNT));
        Member member = memberService.readById(memberId);
        CodeReviewProblem problem = pickProblem();
        Interview interview = interviewRepository.save(Interview.forCodeReview(member));
        codeReviewInterviewRepository.save(CodeReviewInterview.start(interview, problem));
        return new CodeReviewInterviewStartResponse(interview.getId());
    }

    // ACTIVE BASIC 문제 중 하나를 무작위로 고른다. 핵심 포인트가 어긋난 문제는 시드 오류로 보고 내지 않는다(시스템 설계와 같은 방식).
    private CodeReviewProblem pickProblem() {
        List<CodeReviewProblem> problems = problemRepository.findByDifficultyAndState(START_DIFFICULTY,
                CodeReviewProblemState.ACTIVE);
        if (problems.isEmpty()) {
            log.error("출제할 코드 리뷰 문제가 없습니다. difficulty: {}, state: {}", START_DIFFICULTY,
                    CodeReviewProblemState.ACTIVE);
            throw new BadRequestException(PROBLEM_UNAVAILABLE.getMessage());
        }
        CodeReviewProblem problem = problems.get(ThreadLocalRandom.current().nextInt(problems.size()));
        List<CodeReviewCorePoint> corePoints = corePointRepository.findByProblemOrderByPointNoAsc(problem);
        if (!problem.isPlayableWith(corePoints)) {
            log.error("코드 리뷰 문제의 핵심 포인트가 잘못됐습니다. problemId: {}, code: {}, corePointCount: {}",
                    problem.getId(), problem.getCode(), corePoints.size());
            throw new BadRequestException(PROBLEM_UNAVAILABLE.getMessage());
        }
        return problem;
    }

    /**
     * 코드 리뷰 면접을 소유자 확인과 함께 읽는다. code_review_interview 행이 없는 면접 id(다른 유형의 면접 포함)는 404, 다른 회원의 면접은
     * 403이다.
     */
    @Transactional(readOnly = true)
    public CodeReviewInterview readOwnedInterview(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewRepository.findByInterviewId(interviewId)
                .orElseThrow(() -> new NotFoundException(INTERVIEW_NOT_FOUND.getMessage()));
        if (!codeReviewInterview.getInterview().isInterviewee(memberId)) {
            throw new ForbiddenException(NOT_OWNER.getMessage());
        }
        return codeReviewInterview;
    }

    /**
     * {@link #readOwnedInterview}와 같지만 code_review_interview 행에 쓰기 잠금을 걸고, 잠금은 부른 트랜잭션이 끝날 때 풀린다. 리뷰 제출
     * 준비·리뷰 평가 저장·답변 제출 준비·답변 저장이 이 행을 먼저 잠가 차례로 돈다. 진행 락과 평가 상태가 TTL로 풀린 뒤 다시 낸 제출과
     * 앞 시도의 저장이 겹쳐도, 한쪽이 커밋한 뒤에 다른 쪽이 최신 상태로 검사한다.
     *
     * <p>트랜잭션의 첫 읽기로 부른다. MySQL(REPEATABLE READ)은 첫 일반 읽기 때 스냅숏을 정하므로, 잠그기 전에 다른 행을 읽으면 잠금을
     * 기다리는 동안 커밋된 저장이 그 뒤의 읽기에 보이지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CodeReviewInterview readOwnedInterviewForUpdate(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewRepository.findByInterviewIdForUpdate(interviewId)
                .orElseThrow(() -> new NotFoundException(INTERVIEW_NOT_FOUND.getMessage()));
        if (!codeReviewInterview.getInterview().isInterviewee(memberId)) {
            throw new ForbiddenException(NOT_OWNER.getMessage());
        }
        return codeReviewInterview;
    }

    // 꼬리질문과 답변을 한 번씩 읽어 질문 PK로 짝짓는다.
    @Transactional(readOnly = true)
    public CodeReviewDialogue readDialogue(CodeReviewInterview codeReviewInterview) {
        List<CodeReviewQuestion> questions =
                questionRepository.findByCodeReviewInterviewOrderByQuestionOrderAsc(codeReviewInterview);
        Map<Long, CodeReviewAnswer> answersByQuestionId = answerRepository.findByQuestionIn(questions).stream()
                .collect(Collectors.toMap(answer -> answer.getQuestion().getId(), Function.identity()));
        return new CodeReviewDialogue(questions, answersByQuestionId);
    }

    /**
     * 면접·코멘트·질문·답변을 한 트랜잭션(한 스냅샷)에서 읽어, 리뷰 평가나 답변 저장이 그 사이에 커밋돼도 단계·현재 질문·답변이 서로 어긋나지
     * 않게 한다. OSIV가 꺼져 있어 응답 조립도 이 트랜잭션 안에서 끝낸다. 평가 상태(Redis)는 DB를 읽은 뒤에 본다.
     */
    @Transactional(readOnly = true)
    public CodeReviewInterviewResponse findInterview(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = readOwnedInterview(interviewId, memberId);
        CodeReviewReviewResponse review = findReview(codeReviewInterview);
        CodeReviewDialogue dialogue = readDialogue(codeReviewInterview);
        List<CodeReviewQuestionAndAnswerResponse> prevQuestionsAndAnswers = dialogue.answeredQuestions().stream()
                .map(question -> CodeReviewQuestionAndAnswerResponse.of(question, dialogue.readAnswer(question)))
                .toList();
        int submittedCount = (codeReviewInterview.isReviewSubmitted() ? SUBMITTED_REVIEW_COUNT : 0)
                + dialogue.answerCount();
        if (!codeReviewInterview.getInterview().isInProgress()) {
            return CodeReviewInterviewResponse.of(codeReviewInterview, review, null, null, prevQuestionsAndAnswers,
                    submittedCount, null);
        }
        if (!codeReviewInterview.isReviewEvaluated()) {
            String reviewState = codeReviewInterview.isReviewSubmitted()
                    ? findReviewProceedState(interviewId) : NO_PROCEED_STATE;
            return CodeReviewInterviewResponse.of(codeReviewInterview, review, null, null, prevQuestionsAndAnswers,
                    submittedCount, reviewState);
        }
        Optional<CodeReviewQuestion> curQuestion = codeReviewInterview.findCurrentQuestion(dialogue.questions(),
                dialogue.answeredQuestionIds());
        String answerState = curQuestion
                .map(question -> findAnswerProceedState(interviewId, question.getQuestionOrder()))
                .orElse(null);
        // 목과 같이 평가 중이거나 실패한 답변도 낸 수에 넣는다(실패 기록이 사라지면 NONE이 되고 빠진다).
        int curAnswerCount = PENDING.equals(answerState) || FAILED.equals(answerState) ? 1 : 0;
        return CodeReviewInterviewResponse.of(codeReviewInterview, review,
                curQuestion.map(CodeReviewQuestion::getQuestionOrder).orElse(null),
                curQuestion.map(CodeReviewQuestion::getContent).orElse(null),
                prevQuestionsAndAnswers, submittedCount + curAnswerCount, answerState);
    }

    private CodeReviewReviewResponse findReview(CodeReviewInterview codeReviewInterview) {
        if (!codeReviewInterview.isReviewSubmitted()) {
            return null;
        }
        List<CodeReviewComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);
        return CodeReviewReviewResponse.of(codeReviewInterview, comments);
    }

    /**
     * 제출본은 있고 평가는 없는 리뷰의 상태. 기록이 없으면(실패 기록이 사라졌거나 평가가 사라졌다) 실패로 본다. 프론트는 제출본으로 다시 낸다.
     * Redis를 읽지 못하면 조회가 막히지 않게 평가 중으로 두고 WARN만 남긴다. 실패로 두면 다시 내게 되는데, 실제로는 평가 중일 수 있다.
     */
    private String findReviewProceedState(Long interviewId) {
        try {
            return switch (stateStore.findState(interviewId, CodeReviewProceedStateStore.REVIEW_STEP)) {
                case EVALUATING -> PENDING;
                case FAILED, NONE -> FAILED;
            };
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 리뷰 평가 상태 조회 실패 - interviewId: {}", interviewId, e);
            return PENDING;
        }
    }

    /**
     * 현재 질문에 낸 답변의 상태. 기록이 없으면 NONE이다. Redis를 읽지 못하면 조회가 막히지 않게 NONE으로 두고 WARN만 남긴다(시스템 설계와
     * 같다).
     */
    private String findAnswerProceedState(Long interviewId, int questionOrder) {
        try {
            return switch (stateStore.findState(interviewId, questionOrder)) {
                case EVALUATING -> PENDING;
                case FAILED -> FAILED;
                case NONE -> NO_PROCEED_STATE;
            };
        } catch (RuntimeException e) {
            log.warn("코드 리뷰 답변 평가 상태 조회 실패 - interviewId: {}, questionOrder: {}", interviewId, questionOrder,
                    e);
            return NO_PROCEED_STATE;
        }
    }
}
