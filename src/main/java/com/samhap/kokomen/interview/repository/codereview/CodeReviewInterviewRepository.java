package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewInterviewRepository extends JpaRepository<CodeReviewInterview, Long> {

    @EntityGraph(attributePaths = {"interview", "problem"})
    Optional<CodeReviewInterview> findByInterviewId(Long interviewId);
}
