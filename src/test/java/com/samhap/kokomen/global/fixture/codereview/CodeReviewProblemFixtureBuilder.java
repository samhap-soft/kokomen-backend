package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;

/**
 * 기본값은 V60 시드 문제(CodeReviewSeedProblem)와 같다.
 */
public class CodeReviewProblemFixtureBuilder {

    private String code;
    private CodeReviewDifficulty difficulty;
    private CodeReviewProblemState state;
    private String title;
    private String description;
    private String fileName;
    private CodeReviewLanguage language;
    private String sourceCode;
    private String difficultyComment;

    public static CodeReviewProblemFixtureBuilder builder() {
        return new CodeReviewProblemFixtureBuilder();
    }

    public CodeReviewProblemFixtureBuilder code(String code) {
        this.code = code;
        return this;
    }

    public CodeReviewProblemFixtureBuilder difficulty(CodeReviewDifficulty difficulty) {
        this.difficulty = difficulty;
        return this;
    }

    public CodeReviewProblemFixtureBuilder state(CodeReviewProblemState state) {
        this.state = state;
        return this;
    }

    public CodeReviewProblemFixtureBuilder title(String title) {
        this.title = title;
        return this;
    }

    public CodeReviewProblemFixtureBuilder description(String description) {
        this.description = description;
        return this;
    }

    public CodeReviewProblemFixtureBuilder fileName(String fileName) {
        this.fileName = fileName;
        return this;
    }

    public CodeReviewProblemFixtureBuilder language(CodeReviewLanguage language) {
        this.language = language;
        return this;
    }

    public CodeReviewProblemFixtureBuilder sourceCode(String sourceCode) {
        this.sourceCode = sourceCode;
        return this;
    }

    public CodeReviewProblemFixtureBuilder difficultyComment(String difficultyComment) {
        this.difficultyComment = difficultyComment;
        return this;
    }

    public CodeReviewProblem build() {
        return new CodeReviewProblem(
                code != null ? code : CodeReviewSeedProblem.CODE,
                difficulty != null ? difficulty : CodeReviewDifficulty.BASIC,
                state != null ? state : CodeReviewProblemState.ACTIVE,
                title != null ? title : CodeReviewSeedProblem.TITLE,
                description != null ? description : CodeReviewSeedProblem.DESCRIPTION,
                fileName != null ? fileName : CodeReviewSeedProblem.FILE_NAME,
                language != null ? language : CodeReviewLanguage.JAVA,
                sourceCode != null ? sourceCode : CodeReviewSeedProblem.SOURCE_CODE,
                difficultyComment != null ? difficultyComment : CodeReviewSeedProblem.DIFFICULTY_COMMENT
        );
    }
}
