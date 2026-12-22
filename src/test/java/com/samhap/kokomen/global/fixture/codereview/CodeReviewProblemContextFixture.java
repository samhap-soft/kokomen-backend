package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext;
import com.samhap.kokomen.interview.tool.CodeReviewProblemContext.CorePoint;

/**
 * V60 시드 문제(주문 생성 API 추가)의 프롬프트 값. 정본 프롬프트 파일(prompts/code-review-*-order-service.txt)이 이 값으로 만든 글자다.
 */
public final class CodeReviewProblemContextFixture {

    private CodeReviewProblemContextFixture() {
    }

    public static CodeReviewProblemContext orderService() {
        return new CodeReviewProblemContext(101L, CodeReviewSeedProblem.TITLE, CodeReviewSeedProblem.DESCRIPTION,
                CodeReviewSeedProblem.FILE_NAME, CodeReviewLanguage.JAVA, CodeReviewSeedProblem.SOURCE_CODE,
                CodeReviewSeedProblem.DIFFICULTY_COMMENT, CodeReviewSeedProblem.CORE_POINTS.stream()
                .map(point -> new CorePoint(point.pointNo(), point.kind(), point.startLine(), point.endLine(),
                        point.description()))
                .toList());
    }
}
