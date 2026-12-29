package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewCorePointRepository extends JpaRepository<CodeReviewCorePoint, Long> {

    List<CodeReviewCorePoint> findByProblemOrderByPointNoAsc(CodeReviewProblem problem);
}
