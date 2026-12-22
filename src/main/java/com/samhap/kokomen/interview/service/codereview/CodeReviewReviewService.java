package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REVIEW_ALREADY_SUBMITTED;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.REVIEW_NOT_SUBMITTED;

import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.CommentResult;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewReviewEvaluation.PointResult;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepCompletedResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepPendingResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepResultResponse;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.token.service.TokenFacadeService;
import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리뷰 제출의 검사·준비(제출본 저장)·평가 저장과 리뷰 결과 조회. LLM 호출은 준비와 저장 사이(트랜잭션 밖)에서 워커가 한다.
 * 토큰은 평가 저장에 성공한 뒤에만 1개 차감한다. 실패한 제출에는 차감이 없으므로 돌려줄 토큰도 없다(시스템 설계와 같다).
 */
@RequiredArgsConstructor
@Service
public class CodeReviewReviewService {

    private static final int FIRST_QUESTION_ORDER = 1;

    private final CodeReviewInterviewService codeReviewInterviewService;
    private final CodeReviewCommentRepository commentRepository;
    private final CodeReviewCorePointRepository corePointRepository;
    private final CodeReviewCorePointResultRepository corePointResultRepository;
    private final CodeReviewQuestionRepository questionRepository;
    private final CodeReviewProceedStateStore stateStore;
    private final TokenFacadeService tokenFacadeService;
    private final EntityManager entityManager;

    /**
     * 진행 락을 잡기 전에 흔한 오류를 빨리 돌려준다. 소유자(404·403) → 끝난 면접·평가가 끝난 리뷰·평가 중인 리뷰(409) 순서이고, 목과 같이
     * 입력 검증(400)보다 먼저다. 락 안에서 {@link #prepare}가 같은 검사를 다시 한다.
     *
     * @return 문제 코드의 줄 수. 코멘트 줄 범위 검사에 쓴다
     * @throws com.samhap.kokomen.global.exception.ServiceUnavailableException 평가 상태(Redis)를 읽지 못했으면 503
     */
    @Transactional(readOnly = true)
    public int precheck(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        validateSubmittable(codeReviewInterview);
        return codeReviewInterview.getProblem().lineCount();
    }

    // 평가에 실패했거나 기록이 사라진 제출본은 다시 낼 수 있다. 평가 중인 제출본은 다시 내지 못한다.
    private void validateSubmittable(CodeReviewInterview codeReviewInterview) {
        codeReviewInterview.validateReviewSubmittable();
        if (codeReviewInterview.isReviewSubmitted() && stateStore.findState(
                codeReviewInterview.getInterview().getId(), CodeReviewProceedStateStore.REVIEW_STEP)
                == CodeReviewEvaluationState.EVALUATING) {
            throw new ConflictException(REVIEW_ALREADY_SUBMITTED.getMessage());
        }
    }

    /**
     * 진행 락 안에서 {@link #precheck}의 검사를 최신 상태로 다시 하고 제출본을 저장한다. 다시 낸 리뷰면 이전 코멘트를 지우고 새 제출 기준
     * 번호(1부터)로 저장한다. 평가 입력은 값만으로 만들어 트랜잭션 밖에서 LLM을 불러도 지연 로딩이 일어나지 않는다. 이 트랜잭션은 워커에
     * 넘기기 전에 커밋되므로 평가 중에도 면접 조회가 제출본을 돌려준다.
     */
    @Transactional
    public ReviewDraft prepare(Long interviewId, Long memberId, CodeReviewSubmission submission) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        validateSubmittable(codeReviewInterview);
        commentRepository.deleteByCodeReviewInterview(codeReviewInterview);
        codeReviewInterview.submitReview(submission.summary());
        commentRepository.saveAll(submission.comments().stream()
                .map(comment -> new CodeReviewComment(codeReviewInterview, comment.commentNo(), comment.startLine(),
                        comment.endLine(), comment.body()))
                .toList());
        List<CodeReviewCorePoint> corePoints =
                corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem());
        CodeReviewProblemContext problem = CodeReviewProblemContext.of(codeReviewInterview.getProblem(), corePoints);
        return new ReviewDraft(interviewId, memberId, new CodeReviewReviewCommand(interviewId, problem,
                submission.comments(), submission.summary()));
    }

    /**
     * 리뷰 평가를 저장하고 토큰 1개를 차감한다. 준비한 뒤 LLM을 부르는 동안 상태가 바뀌었을 수 있어 평가할 제출본인지 다시 본다(진행 락이
     * 다른 제출을 막지만 락은 TTL로 풀릴 수 있다). 코멘트 판정 → 핵심 포인트 결과 → 리뷰 등급·피드백과 단계 → 1번 꼬리질문 → flush → 차감
     * 순서라, 어디서 실패하든 모두 롤백되고 토큰은 그대로다.
     */
    @Transactional
    public void saveEvaluation(ReviewDraft draft, CodeReviewReviewEvaluation evaluation) {
        CodeReviewInterview codeReviewInterview =
                codeReviewInterviewService.readOwnedInterview(draft.interviewId(), draft.memberId());
        if (!codeReviewInterview.getInterview().isInProgress() || codeReviewInterview.isReviewEvaluated()) {
            throw new IllegalStateException("평가할 리뷰가 아닙니다. interviewId: " + draft.interviewId());
        }
        saveCommentVerdicts(codeReviewInterview, draft, evaluation);
        saveCorePointResults(codeReviewInterview, evaluation);
        codeReviewInterview.completeReview(evaluation.rank(), evaluation.feedback());
        questionRepository.save(new CodeReviewQuestion(codeReviewInterview, FIRST_QUESTION_ORDER,
                evaluation.firstQuestion()));
        chargeToken(draft.memberId());
    }

    private void saveCommentVerdicts(CodeReviewInterview codeReviewInterview, ReviewDraft draft,
                                     CodeReviewReviewEvaluation evaluation) {
        List<CodeReviewComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);
        validateEvaluatedSubmission(codeReviewInterview, comments, draft);
        Map<Integer, CommentResult> resultByCommentNo = evaluation.comments().stream()
                .collect(Collectors.toMap(CommentResult::commentNo, Function.identity()));
        for (CodeReviewComment comment : comments) {
            CommentResult result = resultByCommentNo.get(comment.getCommentNo());
            comment.evaluate(result.verdict(), result.matchedPointNos(), result.reason());
        }
    }

    /**
     * 저장된 제출본이 평가한 제출본과 다르면(그 사이에 다시 냈다) 아무것도 저장하지 않고 실패한다. 코멘트 번호만 보면 안 된다: 프론트는 면접
     * 조회의 코멘트(시작 줄 순서)를 다시 내고 서버는 그 순서로 번호를 다시 붙여, 코멘트 수가 같아도 번호마다 다른 코멘트일 수 있다.
     * 그래서 코멘트(번호·줄 범위·본문)와 총평(found_in_summary의 근거)을 모두 비교한다.
     */
    private static void validateEvaluatedSubmission(CodeReviewInterview codeReviewInterview,
                                                    List<CodeReviewComment> comments, ReviewDraft draft) {
        List<Comment> savedComments = comments.stream()
                .map(comment -> new Comment(comment.getCommentNo(), comment.getStartLine(), comment.getEndLine(),
                        comment.getBody()))
                .sorted(Comparator.comparingInt(Comment::commentNo))
                .toList();
        if (!savedComments.equals(draft.command().comments())
                || !Objects.equals(codeReviewInterview.getReviewSummary(), draft.command().summary())) {
            throw new CodeReviewStaleEvaluationException("평가한 리뷰와 저장된 리뷰가 다릅니다. interviewId: "
                    + draft.interviewId());
        }
    }

    private void saveCorePointResults(CodeReviewInterview codeReviewInterview,
                                      CodeReviewReviewEvaluation evaluation) {
        Map<Integer, Boolean> foundByPointNo = evaluation.points().stream()
                .collect(Collectors.toMap(PointResult::pointNo, PointResult::found));
        List<CodeReviewCorePoint> corePoints =
                corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem());
        corePointResultRepository.saveAll(corePoints.stream()
                .map(point -> new CodeReviewCorePointResult(codeReviewInterview, point,
                        readFound(foundByPointNo, point)))
                .toList());
    }

    private static boolean readFound(Map<Integer, Boolean> foundByPointNo, CodeReviewCorePoint point) {
        Boolean found = foundByPointNo.get(point.getPointNo());
        if (found == null) {
            throw new IllegalStateException("핵심 포인트 판정이 없습니다. pointNo: " + point.getPointNo());
        }
        return found;
    }

    /**
     * useTokens는 REQUIRES_NEW라 호출하는 즉시 따로 커밋되어, 이후 이 트랜잭션이 롤백돼도 돌아오지 않는다. 그래서 저장을 모두 flush로 먼저
     * 실행해 저장에 실패한 평가에는 과금하지 않는다. 토큰이 모자라 차감이 실패하면 저장한 평가도 함께 롤백된다(SystemDesignAnswerService와
     * 같은 순서).
     */
    private void chargeToken(Long memberId) {
        entityManager.flush();
        tokenFacadeService.useTokens(memberId, InterviewMode.ANSWER_TOKEN_COST);
    }

    /**
     * 리뷰 결과 폴링. 평가가 저장돼 있으면 Redis 값과 상관없이 COMPLETED와 리뷰 등급·1번 꼬리질문을 준다(워커는 저장을 커밋한 뒤에 Redis를
     * 바꾸므로 DB가 먼저다). 평가가 없으면 평가 중이면 LLM_PENDING, 실패했거나 기록이 없으면 LLM_FAILED다.
     *
     * @throws ConflictException 리뷰를 아직 내지 않았으면 409
     * @throws com.samhap.kokomen.global.exception.ServiceUnavailableException 평가 상태(Redis)를 읽지 못했으면 503
     */
    @Transactional(readOnly = true)
    public CodeReviewStepResultResponse findReviewResult(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        if (!codeReviewInterview.isReviewSubmitted()) {
            throw new ConflictException(REVIEW_NOT_SUBMITTED.getMessage());
        }
        if (codeReviewInterview.isReviewEvaluated()) {
            CodeReviewQuestion firstQuestion = questionRepository
                    .findByCodeReviewInterviewAndQuestionOrder(codeReviewInterview, FIRST_QUESTION_ORDER)
                    .orElseThrow(() -> new IllegalStateException("평가가 끝난 리뷰에 1번 꼬리질문이 없습니다. interviewId: "
                            + interviewId));
            return CodeReviewStepCompletedResponse.reviewed(codeReviewInterview, firstQuestion);
        }
        CodeReviewEvaluationState state = stateStore.findState(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        return new CodeReviewStepPendingResponse(state == CodeReviewEvaluationState.EVALUATING
                ? InterviewProceedState.LLM_PENDING : InterviewProceedState.LLM_FAILED);
    }

    /**
     * 락 안에서 저장한 리뷰 제출본의 평가 입력. command에는 핵심 포인트가 들어 있으므로 toString은 식별 값만 남긴다.
     */
    public record ReviewDraft(
            Long interviewId,
            Long memberId,
            CodeReviewReviewCommand command
    ) {

        @Override
        public String toString() {
            return "ReviewDraft[interviewId=" + interviewId + ", memberId=" + memberId + ", commentCount="
                    + command.comments().size() + "]";
        }
    }
}
