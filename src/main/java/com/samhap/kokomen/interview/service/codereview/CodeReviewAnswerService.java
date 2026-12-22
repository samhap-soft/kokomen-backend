package com.samhap.kokomen.interview.service.codereview;

import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.ANSWER_ALREADY_SUBMITTED;
import static com.samhap.kokomen.interview.domain.codereview.CodeReviewErrorMessage.QUESTION_NOT_FOUND;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.exception.ConflictException;
import com.samhap.kokomen.global.exception.NotFoundException;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewReportScore;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewAnswerRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewQuestionRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepCompletedResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepPendingResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewStepResultResponse;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.EvaluatedComment;
import com.samhap.kokomen.interview.tool.CodeReviewReviewContext.PointStatus;
import com.samhap.kokomen.interview.tool.CodeReviewTurn;
import com.samhap.kokomen.interview.tool.InterviewProceedState;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.service.MemberService;
import com.samhap.kokomen.token.service.TokenFacadeService;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 꼬리질문 답변의 검사·준비·저장과 답변 결과 조회. LLM 호출은 준비와 저장 사이(트랜잭션 밖)에서 워커가 한다. 답변은 채점에 성공한 뒤에만
 * 저장하고(프론트가 초안을 들고 있다) 토큰도 그때 1개 차감한다. 실패한 제출에는 차감이 없으므로 돌려줄 토큰도 없다(시스템 설계와 같다).
 */
@RequiredArgsConstructor
@Service
public class CodeReviewAnswerService {

    private final CodeReviewInterviewService codeReviewInterviewService;
    private final CodeReviewCorePointRepository corePointRepository;
    private final CodeReviewCorePointResultRepository corePointResultRepository;
    private final CodeReviewCommentRepository commentRepository;
    private final CodeReviewQuestionRepository questionRepository;
    private final CodeReviewAnswerRepository answerRepository;
    private final CodeReviewProceedStateStore stateStore;
    private final TokenFacadeService tokenFacadeService;
    private final MemberService memberService;
    private final EntityManager entityManager;

    /**
     * 진행 락을 잡기 전에 흔한 오류를 빨리 돌려준다. 소유자(404·403) → 끝난 면접 → 리뷰 단계 → 질문 순번 → 채점 중(409 네 가지) 순서이고,
     * 목과 같이 입력 검증(400)보다 먼저다. 락 안에서 {@link #prepare}가 같은 검사를 다시 한다.
     *
     * @param questionOrder 경로의 질문 순번. 숫자로 바꾸지 못했으면 null이고, 지금 질문이 아니다(409)
     * @return 지금 답할 질문의 순번
     * @throws com.samhap.kokomen.global.exception.ServiceUnavailableException 채점 상태(Redis)를 읽지 못했으면 503
     */
    @Transactional(readOnly = true)
    public int precheck(Long interviewId, Long memberId, Integer questionOrder) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        return readAnswerableQuestion(codeReviewInterview, codeReviewInterviewService.readDialogue(codeReviewInterview),
                questionOrder).getQuestionOrder();
    }

    /**
     * 진행 락 안에서 {@link #precheck}의 검사를 최신 상태로 다시 하고, 채점 입력을 값만으로 만든다(트랜잭션 밖에서 LLM을 불러도 지연
     * 로딩이 일어나지 않는다). 리뷰 결과(핵심 포인트별 찾음/놓침, 판정을 붙인 코멘트, 총평)와 지난 턴, 이번 답변을 담는다. 지난 답변의
     * 등급은 넣지 않는다(답변마다 독립으로 채점한다). 아무것도 저장하지 않는다.
     *
     * @param content 검사를 마친 답변(받은 그대로)
     */
    @Transactional(readOnly = true)
    public AnswerDraft prepare(Long interviewId, Long memberId, Integer questionOrder, String content) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        CodeReviewDialogue dialogue = codeReviewInterviewService.readDialogue(codeReviewInterview);
        CodeReviewQuestion question = readAnswerableQuestion(codeReviewInterview, dialogue, questionOrder);
        CodeReviewProblemContext problem = CodeReviewProblemContext.of(codeReviewInterview.getProblem(),
                corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem()));
        List<CodeReviewTurn> previousTurns = dialogue.answeredQuestions().stream()
                .map(answered -> new CodeReviewTurn(answered.getQuestionOrder(), answered.getContent(),
                        dialogue.readAnswer(answered).getContent()))
                .toList();
        CodeReviewAnswerCommand command = new CodeReviewAnswerCommand(interviewId, problem,
                readReviewContext(codeReviewInterview), previousTurns,
                new CodeReviewTurn(question.getQuestionOrder(), question.getContent(), content));
        return new AnswerDraft(interviewId, memberId, question.getQuestionOrder(), content, command);
    }

    // 핵심 포인트는 번호 순서, 코멘트는 리뷰 평가 입력과 같은 번호 순서다.
    private CodeReviewReviewContext readReviewContext(CodeReviewInterview codeReviewInterview) {
        List<PointStatus> points = corePointResultRepository.findByCodeReviewInterview(codeReviewInterview).stream()
                .map(result -> new PointStatus(result.getCorePoint().getPointNo(), result.isFound()))
                .sorted(Comparator.comparingInt(PointStatus::pointNo))
                .toList();
        List<EvaluatedComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview).stream()
                        .sorted(Comparator.comparingInt(CodeReviewComment::getCommentNo))
                        .map(comment -> new EvaluatedComment(comment.getCommentNo(), comment.getStartLine(),
                                comment.getEndLine(), comment.getBody(), comment.getVerdict(),
                                comment.getMatchedPointNos()))
                        .toList();
        return new CodeReviewReviewContext(points, comments, codeReviewInterview.getReviewSummary());
    }

    /**
     * 1·2번째 답변과 다음 꼬리질문을 저장하고 토큰 1개를 차감한다. 준비한 뒤 LLM을 부르는 동안 상태가 바뀌었을 수 있어 답할 수 있는지 다시
     * 본다(진행 락이 다른 제출을 막지만 락은 TTL로 풀릴 수 있다). 답변 → 다음 질문 → flush → 차감 순서라, 어디서 실패하든 모두 롤백되고
     * 토큰은 그대로다.
     *
     * @throws ConflictException 그 사이에 같은 질문의 답이 저장됐으면 409 {@code 지금 질문이 아니에요.}
     */
    @Transactional
    public void saveAnswer(AnswerDraft draft, CodeReviewAnswerEvaluation evaluation) {
        if (draft.isLast()) {
            throw new IllegalArgumentException("마지막 답변은 saveLastAnswer로 저장합니다. questionOrder: "
                    + draft.questionOrder());
        }
        CodeReviewInterview codeReviewInterview =
                codeReviewInterviewService.readOwnedInterview(draft.interviewId(), draft.memberId());
        CodeReviewQuestion question = readCurrentQuestion(codeReviewInterview,
                codeReviewInterviewService.readDialogue(codeReviewInterview), draft.questionOrder());
        answerRepository.save(new CodeReviewAnswer(question, draft.content(), evaluation.rank(),
                evaluation.feedback()));
        questionRepository.save(new CodeReviewQuestion(codeReviewInterview, question.getQuestionOrder() + 1,
                evaluation.nextQuestion()));
        chargeToken(draft.memberId());
    }

    /**
     * 마지막 답변을 저장하고 면접을 끝낸 뒤 토큰 1개를 차감한다. 리포트 점수(핵심 포인트 발견률과 등급 4개), 종합 피드백, 등급 점수 합을
     * 같은 트랜잭션에 저장하므로 COMPLETED가 보이면 리포트를 바로 조립할 수 있다. 회원 점수는 차감 뒤에 더하고, 그 뒤에는 아무것도
     * 하지 않는다(SystemDesignAnswerService와 같은 순서).
     */
    @Transactional
    public void saveLastAnswer(AnswerDraft draft, CodeReviewEndEvaluation evaluation) {
        if (!draft.isLast()) {
            throw new IllegalArgumentException("마지막 답변이 아닙니다. questionOrder: " + draft.questionOrder());
        }
        Member member = memberService.readById(draft.memberId());
        CodeReviewInterview codeReviewInterview =
                codeReviewInterviewService.readOwnedInterview(draft.interviewId(), draft.memberId());
        CodeReviewDialogue dialogue = codeReviewInterviewService.readDialogue(codeReviewInterview);
        CodeReviewQuestion question = readCurrentQuestion(codeReviewInterview, dialogue, draft.questionOrder());
        answerRepository.save(new CodeReviewAnswer(question, draft.content(), evaluation.rank(),
                evaluation.feedback()));
        List<AnswerRank> ranks = collectRanks(codeReviewInterview, dialogue, evaluation.rank());
        List<CodeReviewCorePointResult> pointResults =
                corePointResultRepository.findByCodeReviewInterview(codeReviewInterview);
        int foundCount = Math.toIntExact(pointResults.stream()
                .filter(CodeReviewCorePointResult::isFound)
                .count());
        codeReviewInterview.finish(CodeReviewReportScore.calculate(foundCount, pointResults.size(), ranks));
        int totalScore = ranks.stream()
                .mapToInt(AnswerRank::getScore)
                .sum();
        codeReviewInterview.getInterview().evaluate(evaluation.totalFeedback(), totalScore);
        chargeToken(draft.memberId());
        // 회원 UPDATE가 차감 전 flush에 들어가지 않도록 점수는 차감 뒤에 더한다. 이유는 chargeToken에 적었다.
        member.addScore(totalScore);
    }

    // 리뷰 등급, 앞 꼬리질문 답변의 등급(순번 순서), 마지막 답변 등급. 모두 4개다(CodeReviewReportScore가 검사한다).
    private static List<AnswerRank> collectRanks(CodeReviewInterview codeReviewInterview, CodeReviewDialogue dialogue,
                                                 AnswerRank lastRank) {
        List<AnswerRank> ranks = new ArrayList<>();
        ranks.add(codeReviewInterview.getReviewAnswerRank());
        dialogue.answeredQuestions().forEach(question -> ranks.add(dialogue.readAnswer(question).getAnswerRank()));
        ranks.add(lastRank);
        return ranks;
    }

    /**
     * useTokens는 REQUIRES_NEW라 호출하는 즉시 따로 커밋되어, 이후 이 트랜잭션이 롤백돼도 돌아오지 않는다. 그래서 저장을 모두 flush로 먼저
     * 실행해 저장에 실패한 답변에는 과금하지 않는다. 토큰이 모자라 차감이 실패하면 저장한 답변도 함께 롤백된다.
     *
     * <p>이 flush에 회원 UPDATE가 들어가면 안 된다. 토큰 구매가 토큰 락을 쥔 채 회원 행 S 락을 기다리므로, 회원 행 X 락을 쥔 채 토큰
     * 락을 기다리면 서로를 기다리다 차감이 실패한다(SystemDesignAnswerService와 같은 순서).
     */
    private void chargeToken(Long memberId) {
        entityManager.flush();
        tokenFacadeService.useTokens(memberId, InterviewMode.ANSWER_TOKEN_COST);
    }

    // 지금 질문인지 보고 채점 중인 답변이 있으면 409다. 채점에 실패했거나 기록이 사라진 답변은 다시 낼 수 있다.
    private CodeReviewQuestion readAnswerableQuestion(CodeReviewInterview codeReviewInterview,
                                                      CodeReviewDialogue dialogue, Integer questionOrder) {
        CodeReviewQuestion question = readCurrentQuestion(codeReviewInterview, dialogue, questionOrder);
        if (stateStore.findState(codeReviewInterview.getInterview().getId(), question.getQuestionOrder())
                == CodeReviewEvaluationState.EVALUATING) {
            throw new ConflictException(ANSWER_ALREADY_SUBMITTED.getMessage());
        }
        return question;
    }

    // 끝난 면접 → 리뷰 단계 → 질문 순번 순서로 검사하고 지금 답할 질문을 돌려준다.
    private static CodeReviewQuestion readCurrentQuestion(CodeReviewInterview codeReviewInterview,
                                                          CodeReviewDialogue dialogue, Integer questionOrder) {
        Optional<CodeReviewQuestion> currentQuestion = codeReviewInterview.findCurrentQuestion(dialogue.questions(),
                dialogue.answeredQuestionIds());
        codeReviewInterview.validateAnswerable(questionOrder,
                currentQuestion.map(CodeReviewQuestion::getQuestionOrder).orElse(null));
        return currentQuestion.orElseThrow();
    }

    /**
     * 그 질문에 답이 저장돼 있으면 Redis 값과 상관없이 COMPLETED와 그 답을 처리한 결과를 준다(워커는 저장을 커밋한 뒤에 Redis를 바꾸므로
     * DB가 먼저다). 답이 없으면 지금 질문이고, 채점 중이면 LLM_PENDING, 실패했거나 기록이 없으면 LLM_FAILED다(목과 같다).
     * 목과 같이 면접(404)과 소유자(403)를 먼저 보고, 질문 순번을 숫자로 바꾸지 못했으면(null) 없는 질문으로 알린다.
     *
     * @throws NotFoundException 그 순번의 질문이 아직 없다(순번이 null인 경우 포함)
     * @throws com.samhap.kokomen.global.exception.ServiceUnavailableException 채점 상태(Redis)를 읽지 못했으면 503
     */
    @Transactional(readOnly = true)
    public CodeReviewStepResultResponse findAnswerResult(Long interviewId, Long memberId, Integer questionOrder) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        if (questionOrder == null) {
            throw new NotFoundException(QUESTION_NOT_FOUND.getMessage());
        }
        CodeReviewQuestion question = questionRepository
                .findByCodeReviewInterviewAndQuestionOrder(codeReviewInterview, questionOrder)
                .orElseThrow(() -> new NotFoundException(QUESTION_NOT_FOUND.getMessage()));
        Optional<CodeReviewAnswer> answer = answerRepository.findByQuestion(question);
        if (answer.isPresent()) {
            return createCompletedResponse(codeReviewInterview, question, answer.get());
        }
        CodeReviewEvaluationState state = stateStore.findState(interviewId, question.getQuestionOrder());
        return new CodeReviewStepPendingResponse(state == CodeReviewEvaluationState.EVALUATING
                ? InterviewProceedState.LLM_PENDING : InterviewProceedState.LLM_FAILED);
    }

    // 1·2번째 답변의 결과는 그 답을 저장할 때 함께 저장한 다음 질문이다. 마지막 답변이면 면접이 끝났고 다음 질문이 없다.
    private CodeReviewStepCompletedResponse createCompletedResponse(CodeReviewInterview codeReviewInterview,
                                                                    CodeReviewQuestion question,
                                                                    CodeReviewAnswer answer) {
        if (question.isLast()) {
            return CodeReviewStepCompletedResponse.finished(answer);
        }
        CodeReviewQuestion nextQuestion = questionRepository
                .findByCodeReviewInterviewAndQuestionOrder(codeReviewInterview, question.getQuestionOrder() + 1)
                .orElseThrow(() -> new IllegalStateException("답이 저장된 꼬리질문의 다음 질문이 없습니다. interviewId: "
                        + codeReviewInterview.getInterview().getId() + ", questionOrder: "
                        + question.getQuestionOrder()));
        return CodeReviewStepCompletedResponse.answered(answer, nextQuestion);
    }

    /**
     * 락 안에서 준비한 답변. content는 받은 그대로의 답변이고 questionOrder는 답하는 질문의 순번이다. command에는 핵심 포인트가 들어
     * 있으므로 toString은 식별 값만 남긴다.
     */
    public record AnswerDraft(
            Long interviewId,
            Long memberId,
            int questionOrder,
            String content,
            CodeReviewAnswerCommand command
    ) {

        public boolean isLast() {
            return command.isLast();
        }

        @Override
        public String toString() {
            return "AnswerDraft[interviewId=" + interviewId + ", memberId=" + memberId + ", questionOrder="
                    + questionOrder + "]";
        }
    }
}
