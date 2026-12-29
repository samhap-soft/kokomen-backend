package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewAnswer;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewQuestion;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeReviewAnswerRepository extends JpaRepository<CodeReviewAnswer, Long> {

    List<CodeReviewAnswer> findByQuestionIn(Collection<CodeReviewQuestion> questions);

    Optional<CodeReviewAnswer> findByQuestion(CodeReviewQuestion question);
}
