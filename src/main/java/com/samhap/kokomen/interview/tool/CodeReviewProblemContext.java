package com.samhap.kokomen.interview.tool;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import java.util.List;

/**
 * LLM 프롬프트에 넣는 문제 값. 엔티티를 트랜잭션 밖(워커)으로 넘기지 않도록 값만 담는다. system 프롬프트는 이 값만으로 만들어 같은 문제면
 * 글자 그대로 같다(캐시 프리픽스).
 *
 * @param corePoints 핵심 포인트(번호 순서)
 */
public record CodeReviewProblemContext(
        Long problemId,
        String title,
        String description,
        String fileName,
        CodeReviewLanguage language,
        String sourceCode,
        String difficultyComment,
        List<CorePoint> corePoints
) {

    public CodeReviewProblemContext {
        corePoints = List.copyOf(corePoints);
    }

    public static CodeReviewProblemContext of(CodeReviewProblem problem, List<CodeReviewCorePoint> corePoints) {
        return new CodeReviewProblemContext(problem.getId(), problem.getTitle(), problem.getDescription(),
                problem.getFileName(), problem.getLanguage(), problem.getSourceCode(), problem.getDifficultyComment(),
                corePoints.stream()
                        .map(point -> new CorePoint(point.getPointNo(), point.getKind(), point.getStartLine(),
                                point.getEndLine(), point.getDescription()))
                        .toList());
    }

    public List<Integer> corePointNos() {
        return corePoints.stream()
                .map(CorePoint::pointNo)
                .toList();
    }

    /**
     * 핵심 포인트 하나. 줄 범위가 없으면 startLine과 endLine이 모두 null이다.
     */
    public record CorePoint(
            int pointNo,
            CodeReviewCorePointKind kind,
            Integer startLine,
            Integer endLine,
            String description
    ) {
    }
}
