package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.global.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 핵심 포인트. 운영자가 문제마다 2~4개 정하는 "꼭 찾아야 하는 문제점"이다. pointNo는 문제 안 번호(1부터)이고 API의 core_points[].id와
 * LLM 판정의 point_id다. 줄에 묶기 어려운 항목은 줄 범위가 없다(둘 다 NULL). 면접이 끝나기 전에는 어떤 응답에도 넣지 않는다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_core_point", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_core_point_no", columnNames = {"problem_id", "point_no"})
})
public class CodeReviewCorePoint extends BaseEntity {

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "problem_id", nullable = false)
    private CodeReviewProblem problem;

    @Column(name = "point_no", nullable = false)
    private Integer pointNo;

    @Column(name = "kind", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewCorePointKind kind;

    @Column(name = "description", nullable = false, length = 300)
    private String description;

    @Column(name = "start_line")
    private Integer startLine;

    @Column(name = "end_line")
    private Integer endLine;

    public CodeReviewCorePoint(CodeReviewProblem problem, Integer pointNo, CodeReviewCorePointKind kind,
                               String description, Integer startLine, Integer endLine) {
        this.problem = problem;
        this.pointNo = pointNo;
        this.kind = kind;
        this.description = description;
        this.startLine = startLine;
        this.endLine = endLine;
    }

    public boolean hasLineRange() {
        return startLine != null && endLine != null;
    }
}
