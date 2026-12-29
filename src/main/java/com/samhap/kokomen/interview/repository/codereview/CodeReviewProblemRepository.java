package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewProblemRepository extends JpaRepository<CodeReviewProblem, Long> {

    List<CodeReviewProblem> findByDifficultyAndState(CodeReviewDifficulty difficulty, CodeReviewProblemState state);
}
