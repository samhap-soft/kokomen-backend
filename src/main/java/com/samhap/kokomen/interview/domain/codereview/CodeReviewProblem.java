package com.samhap.kokomen.interview.domain.codereview;

import com.samhap.kokomen.global.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 코드 리뷰 문제(V59, 시드로 넣는다). 동료가 새 파일 하나를 추가한 PR이다. 면접 기록이 이 행과 핵심 포인트 행을 참조하므로 한 번
 * 넣은 내용은 고치지 않는다. 내용을 바꿀 때는 새 code로 문제를 넣고 이전 문제를 INACTIVE로 돌린다.
 *
 * <p>code는 문제 식별자이고, API의 problem.code는 sourceCode(PR에 추가된 파일 내용)다. sourceCode의 줄바꿈은 {@code \n}이고 줄 번호는
 * 프론트와 같이 {@code code.split("\n")}의 순서다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "code_review_problem", uniqueConstraints = {
        @UniqueConstraint(name = "uk_code_review_problem_code", columnNames = {"code"})
}, indexes = {
        @Index(name = "idx_code_review_problem_difficulty_state", columnList = "difficulty, state")
})
public class CodeReviewProblem extends BaseEntity {

    public static final int MIN_CORE_POINT_COUNT = 2;
    public static final int MAX_CORE_POINT_COUNT = 4;

    private static final String LINE_SEPARATOR = "\n";
    private static final int FIRST_LINE = 1;
    private static final int FIRST_POINT_NO = 1;

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @Column(name = "code", nullable = false, length = 50)
    private String code;

    @Column(name = "difficulty", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewDifficulty difficulty;

    @Column(name = "state", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewProblemState state;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "description", nullable = false, length = 2_000)
    private String description;

    @Column(name = "file_name", nullable = false, length = 100)
    private String fileName;

    @Column(name = "language", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private CodeReviewLanguage language;

    @Column(name = "source_code", nullable = false, columnDefinition = "TEXT")
    private String sourceCode;

    @Column(name = "difficulty_comment", nullable = false, length = 500)
    private String difficultyComment;

    public CodeReviewProblem(String code, CodeReviewDifficulty difficulty, CodeReviewProblemState state, String title,
                             String description, String fileName, CodeReviewLanguage language, String sourceCode,
                             String difficultyComment) {
        this.code = code;
        this.difficulty = difficulty;
        this.state = state;
        this.title = title;
        this.description = description;
        this.fileName = fileName;
        this.language = language;
        this.sourceCode = sourceCode;
        this.difficultyComment = difficultyComment;
    }

    /**
     * JS {@code code.split("\n").length}와 같다. Java {@code split}은 끝의 빈 문자열을 버리므로 한도 -1로 끝의 빈 줄도 센다.
     */
    public int lineCount() {
        return sourceCode.split(LINE_SEPARATOR, -1).length;
    }

    /**
     * 이 문제를 낼 수 있는지 본다. 핵심 포인트가 {@value #MIN_CORE_POINT_COUNT}~{@value #MAX_CORE_POINT_COUNT}개이고, 번호가
     * 1부터 빠짐없이 순서대로이며, 줄 범위가 있으면 {@code 1 ≤ 시작 ≤ 끝 ≤ 줄 수}여야 한다. 어긋난 문제는 끝까지 채점하거나 리포트에서
     * 줄을 강조할 수 없으므로 시드 오류로 보고 내지 않는다.
     *
     * @param corePoints 이 문제의 핵심 포인트(번호 순서)
     */
    public boolean isPlayableWith(List<CodeReviewCorePoint> corePoints) {
        if (corePoints.size() < MIN_CORE_POINT_COUNT || corePoints.size() > MAX_CORE_POINT_COUNT) {
            return false;
        }
        int lineCount = lineCount();
        for (int index = 0; index < corePoints.size(); index++) {
            CodeReviewCorePoint corePoint = corePoints.get(index);
            if (corePoint.getPointNo() != FIRST_POINT_NO + index || !hasValidLineRange(corePoint, lineCount)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasValidLineRange(CodeReviewCorePoint corePoint, int lineCount) {
        Integer startLine = corePoint.getStartLine();
        Integer endLine = corePoint.getEndLine();
        if (startLine == null || endLine == null) {
            return startLine == null && endLine == null;
        }
        return FIRST_LINE <= startLine && startLine <= endLine && endLine <= lineCount;
    }
}
