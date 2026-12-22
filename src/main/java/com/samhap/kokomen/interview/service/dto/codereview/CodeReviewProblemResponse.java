package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;

/**
 * 문제(PR). code는 PR에 추가된 파일 내용이다. 핵심 포인트와 난이도 코멘트는 리포트에서만 따로 준다.
 */
public record CodeReviewProblemResponse(
        String title,
        String description,
        String fileName,
        CodeReviewLanguage language,
        String code
) {

    public static CodeReviewProblemResponse from(CodeReviewProblem problem) {
        return new CodeReviewProblemResponse(problem.getTitle(), problem.getDescription(), problem.getFileName(),
                problem.getLanguage(), problem.getSourceCode());
    }
}
