package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewQuestionRepository extends JpaRepository<CodeReviewQuestion, Long> {

    List<CodeReviewQuestion> findByCodeReviewInterviewOrderByQuestionOrderAsc(CodeReviewInterview codeReviewInterview);

    Optional<CodeReviewQuestion> findByCodeReviewInterviewAndQuestionOrder(CodeReviewInterview codeReviewInterview,
                                                                          Integer questionOrder);
}
