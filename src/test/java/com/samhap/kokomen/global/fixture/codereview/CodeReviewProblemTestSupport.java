package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCorePointRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewProblemRepository;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * 코드 리뷰 문제 하나를 핵심 포인트 3개까지 저장한다. 문구와 코드는 V60 시드 문제(CodeReviewSeedProblem)와 같다.
 * MySQLDatabaseCleaner가 매 테스트 전에 모든 테이블을 TRUNCATE해 Flyway 시드가 남지 않으므로 테스트는 문제를 이것으로 만든다.
 */
@Component
public class CodeReviewProblemTestSupport {

    // code_review_problem.code가 UNIQUE라 부를 때마다 다른 code를 쓴다.
    private static final AtomicInteger CODE_SEQUENCE = new AtomicInteger();

    private final CodeReviewProblemRepository problemRepository;
    private final CodeReviewCorePointRepository corePointRepository;

    public CodeReviewProblemTestSupport(CodeReviewProblemRepository problemRepository,
                                        CodeReviewCorePointRepository corePointRepository) {
        this.problemRepository = problemRepository;
        this.corePointRepository = corePointRepository;
    }

    public CodeReviewProblem saveProblem() {
        return saveProblem(CodeReviewProblemFixtureBuilder.builder());
    }

    public CodeReviewProblem saveProblem(CodeReviewProblemFixtureBuilder problemBuilder) {
        CodeReviewProblem problem = problemRepository.save(problemBuilder
                .code(CodeReviewSeedProblem.CODE + "_" + CODE_SEQUENCE.incrementAndGet())
                .build());
        saveCorePoints(problem, CodeReviewSeedProblem.CORE_POINTS);
        return problem;
    }

    public List<CodeReviewCorePoint> saveCorePoints(CodeReviewProblem problem,
                                                    List<CodeReviewSeedProblem.CorePoint> corePoints) {
        return corePointRepository.saveAll(corePoints.stream()
                .map(point -> new CodeReviewCorePoint(problem, point.pointNo(), point.kind(), point.description(),
                        point.startLine(), point.endLine()))
                .toList());
    }
}
