package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.global.domain.BaseEntity;
import com.samhap.kokomen.global.persistence.IntegerListJsonConverter;
import com.samhap.kokomen.interview.domain.systemdesign.SystemDesignText;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 리뷰 코멘트와 그 판정. 리뷰를 낼 때 코멘트마다 한 행을 넣고, 평가가 끝나면 같은 행에 판정(verdict, 짚은 핵심 포인트 번호, 이유)을
 * 기록한다. commentNo는 면접 안에서 제출 순서대로 붙인 번호(1부터)이고 API의 comment_id다. 평가에 실패한 리뷰를 다시 내면 이전 행을
 * 지우고 새 제출 기준으로 1부터 다시 붙인다.
 *
 * <p>판정을 문제 id와 함께 남겨, 운영자가 문제별 VALID_EXTRA 코멘트를 보고 핵심 포인트를 보강할 수 있게 한다(idx_..._problem_verdict).
 * 본문은 마크다운을 해석하지 않고 받은 그대로 저장한다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_comment", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_comment_no", columnNames = {"code_review_interview_id", "comment_no"})
}, indexes = {
        @Index(name = "idx_code_review_comment_problem_verdict", columnList = "problem_id, verdict")
})
public class CodeReviewComment extends BaseEntity {

    public static final int MAX_REASON_LENGTH = 500;

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "code_review_interview_id", nullable = false)
    private CodeReviewInterview codeReviewInterview;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "problem_id", nullable = false)
    private CodeReviewProblem problem;

    @Column(name = "comment_no", nullable = false)
    private Integer commentNo;

    @Column(name = "start_line", nullable = false)
    private Integer startLine;

    @Column(name = "end_line", nullable = false)
    private Integer endLine;

    @Column(name = "body", nullable = false, length = CodeReviewSubmission.MAX_COMMENT_BODY_LENGTH)
    private String body;

    // 평가 전에는 NULL이다.
    @Column(name = "verdict", length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewCommentVerdict verdict;

    @Column(name = "reason", length = MAX_REASON_LENGTH)
    private String reason;

    // MATCHED이면 짚은 핵심 포인트 번호(오름차순), 아니면 빈 배열이다. 평가 전에는 NULL이다.
    @Convert(converter = IntegerListJsonConverter.class)
    @Column(name = "matched_point_nos", columnDefinition = "JSON")
    private List<Integer> matchedPointNos;

    public CodeReviewComment(CodeReviewInterview codeReviewInterview, Integer commentNo, Integer startLine,
                             Integer endLine, String body) {
        this.codeReviewInterview = codeReviewInterview;
        this.problem = codeReviewInterview.getProblem();
        this.commentNo = commentNo;
        this.startLine = startLine;
        this.endLine = endLine;
        this.body = body;
    }

    /**
     * 서버가 검증한 판정을 기록한다. LLM이 쓴 이유는 길이를 믿지 않고 저장 직전에 컬럼 한도로 자른다.
     */
    public void evaluate(CodeReviewCommentVerdict verdict, List<Integer> matchedPointNos, String reason) {
        this.verdict = verdict;
        this.matchedPointNos = List.copyOf(matchedPointNos);
        this.reason = SystemDesignText.truncate(reason, MAX_REASON_LENGTH);
    }

    public boolean isEvaluated() {
        return verdict != null;
    }
}
