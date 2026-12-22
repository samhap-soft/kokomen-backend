package com.samhap.kokomen.interview.service.dto.codereview;

/**
 * 핵심 포인트의 대표 줄 범위(1부터, 끝 줄 포함).
 */
public record CodeReviewLineRangeResponse(
        Integer startLine,
        Integer endLine
) {

    // 줄 범위가 없는 핵심 포인트(시작·끝 줄이 모두 NULL)는 null이라 리포트에서 line_range 키가 빠진다(전역 non_null).
    public static CodeReviewLineRangeResponse of(Integer startLine, Integer endLine) {
        if (startLine == null) {
            return null;
        }
        return new CodeReviewLineRangeResponse(startLine, endLine);
    }
}
