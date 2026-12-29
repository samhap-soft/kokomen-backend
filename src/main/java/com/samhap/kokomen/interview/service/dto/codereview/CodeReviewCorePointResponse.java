package com.samhap.kokomen.interview.service.dto.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import java.util.List;

/**
 * 리포트의 핵심 포인트 하나. id는 문제 안 번호(point_no)다. isFound는 리뷰(코멘트나 총평)가 짚었는지이고(JSON 키 is_found),
 * matchedCommentIds는 이 포인트를 짚은 MATCHED 코멘트 번호(오름차순)라 총평에서만 짚었으면 비어 있다.
 *
 * @param lineRange 줄 범위가 없으면 null이고 키가 빠진다
 */
public record CodeReviewCorePointResponse(
        Integer id,
        CodeReviewCorePointKind kind,
        CodeReviewLineRangeResponse lineRange,
        String description,
        Boolean isFound,
        List<Integer> matchedCommentIds
) {
}
