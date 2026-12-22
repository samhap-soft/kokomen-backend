package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.global.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 핵심 포인트 판정 결과. 리뷰 평가를 저장할 때 핵심 포인트마다 한 행씩 넣는다. found는 코멘트나 총평에서 그 포인트를 짚었는지다
 * (API의 core_points[].is_found). 어느 코멘트가 짚었는지는 코멘트 판정(matched_point_nos)에서 모은다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_core_point_result", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_core_point_result_point",
                columnNames = {"code_review_interview_id", "core_point_id"})
}, indexes = {
        @Index(name = "idx_code_review_core_point_result_point_id", columnList = "core_point_id")
})
public class CodeReviewCorePointResult extends BaseEntity {

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "code_review_interview_id", nullable = false)
    private CodeReviewInterview codeReviewInterview;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "core_point_id", nullable = false)
    private CodeReviewCorePoint corePoint;

    @Column(name = "found", nullable = false)
    private boolean found;

    public CodeReviewCorePointResult(CodeReviewInterview codeReviewInterview, CodeReviewCorePoint corePoint,
                                     boolean found) {
        this.codeReviewInterview = codeReviewInterview;
        this.corePoint = corePoint;
        this.found = found;
    }
}
