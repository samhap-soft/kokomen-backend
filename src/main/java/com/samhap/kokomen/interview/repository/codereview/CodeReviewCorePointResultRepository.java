package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointResult;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewCorePointResultRepository extends JpaRepository<CodeReviewCorePointResult, Long> {

    List<CodeReviewCorePointResult> findByCodeReviewInterview(CodeReviewInterview codeReviewInterview);
}
