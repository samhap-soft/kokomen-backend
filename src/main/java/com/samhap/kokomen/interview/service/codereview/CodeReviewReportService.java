package com.samhap.kokomen.interview.service.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCommentVerdict;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointResultRepository;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewCorePointResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewFeedbackResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewLineRangeResponse;
import com.samhap.kokomen.interview.service.dto.codereview.CodeReviewReportResponse;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 끝난 코드 리뷰 면접의 리포트. 리뷰 평가와 마지막 답변을 저장할 때 함께 저장한 값(코멘트 판정, 핵심 포인트 결과, 리포트 점수, 종합
 * 피드백, 등급 점수 합)을 조립만 하므로 LLM을 부르지 않는다.
 */
@RequiredArgsConstructor
@Service
public class CodeReviewReportService {

    private final CodeReviewInterviewService codeReviewInterviewService;
    private final CodeReviewCorePointRepository corePointRepository;
    private final CodeReviewCorePointResultRepository corePointResultRepository;
    private final CodeReviewCommentRepository commentRepository;

    /**
     * 소유자(404·403) → 끝난 면접(409) 순서로 본다. OSIV가 꺼져 있어 응답 조립도 이 읽기 트랜잭션 안에서 끝낸다. 핵심 포인트·결과·
     * 코멘트·질문·답변을 목록마다 한 번씩 읽어 메모리에서 짝짓는다(원소마다 다시 읽지 않는다).
     */
    @Transactional(readOnly = true)
    public CodeReviewReportResponse findReport(Long interviewId, Long memberId) {
        CodeReviewInterview codeReviewInterview = codeReviewInterviewService.readOwnedInterview(interviewId, memberId);
        codeReviewInterview.validateReportReady();
        List<CodeReviewComment> comments =
                commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(codeReviewInterview);
        validateEvaluated(codeReviewInterview, comments);
        CodeReviewDialogue dialogue = codeReviewInterviewService.readDialogue(codeReviewInterview);
        List<CodeReviewFeedbackResponse> feedbacks = dialogue.answeredQuestions().stream()
                .map(question -> CodeReviewFeedbackResponse.of(question, dialogue.readAnswer(question)))
                .toList();
        return CodeReviewReportResponse.of(codeReviewInterview, createCorePoints(codeReviewInterview, comments),
                comments, feedbacks);
    }

    // 빠진 판정을 다른 판정으로 지어내지 않는다. 끝난 면접의 코멘트에 판정이 없으면 저장이 어긋난 것이다.
    private static void validateEvaluated(CodeReviewInterview codeReviewInterview, List<CodeReviewComment> comments) {
        comments.stream()
                .filter(comment -> !comment.isEvaluated())
                .findFirst()
                .ifPresent(comment -> {
                    throw new IllegalStateException("끝난 코드 리뷰 면접에 판정이 없는 코멘트가 있습니다. interviewId: "
                            + codeReviewInterview.getInterview().getId() + ", commentNo: " + comment.getCommentNo());
                });
    }

    // 문제의 핵심 포인트 번호 순서로 결과와 짚은 코멘트를 붙인다. 결과는 리뷰 평가를 저장할 때 포인트마다 하나씩 저장했다.
    private List<CodeReviewCorePointResponse> createCorePoints(CodeReviewInterview codeReviewInterview,
                                                               List<CodeReviewComment> comments) {
        Map<Long, Boolean> foundByPointId = corePointResultRepository.findByCodeReviewInterview(codeReviewInterview)
                .stream()
                .collect(Collectors.toMap(result -> result.getCorePoint().getId(),
                        CodeReviewCorePointResult::isFound));
        return corePointRepository.findByProblemOrderByPointNoAsc(codeReviewInterview.getProblem()).stream()
                .map(point -> new CodeReviewCorePointResponse(point.getPointNo(), point.getKind(),
                        CodeReviewLineRangeResponse.of(point.getStartLine(), point.getEndLine()),
                        point.getDescription(), readFound(codeReviewInterview, foundByPointId, point),
                        findMatchedCommentNos(comments, point)))
                .toList();
    }

    private static boolean readFound(CodeReviewInterview codeReviewInterview, Map<Long, Boolean> foundByPointId,
                                     CodeReviewCorePoint point) {
        Boolean found = foundByPointId.get(point.getId());
        if (found == null) {
            throw new IllegalStateException("끝난 코드 리뷰 면접에 핵심 포인트 결과가 없습니다. interviewId: %d, pointNo: %d"
                    .formatted(codeReviewInterview.getInterview().getId(), point.getPointNo()));
        }
        return found;
    }

    // 이 포인트를 짚은 MATCHED 코멘트의 번호(오름차순). 총평에서만 짚었으면 비어 있다.
    private static List<Integer> findMatchedCommentNos(List<CodeReviewComment> comments, CodeReviewCorePoint point) {
        return comments.stream()
                .filter(comment -> comment.getVerdict() == CodeReviewCommentVerdict.MATCHED
                        && comment.getMatchedPointNos().contains(point.getPointNo()))
                .map(CodeReviewComment::getCommentNo)
                .sorted()
                .toList();
    }
}
