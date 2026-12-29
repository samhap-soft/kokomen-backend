package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CodeReviewCommentRepository extends JpaRepository<CodeReviewComment, Long> {

    // API의 코멘트 순서(시작 줄 → 제출 순서)다.
    List<CodeReviewComment> findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(
            CodeReviewInterview codeReviewInterview);

    /**
     * 평가에 실패한 리뷰를 다시 낼 때 이전 코멘트를 지운다. Hibernate는 flush 때 INSERT를 DELETE보다 먼저 보내므로, 엔티티 삭제로는 같은
     * 트랜잭션에서 같은 번호로 다시 저장하면 (면접, 번호) 유니크에 걸린다. 그래서 일괄 DELETE를 바로 실행한다. 지운 행을 영속성 컨텍스트에
     * 올려 두지 않은 채로 부른다.
     */
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM CodeReviewComment c WHERE c.codeReviewInterview = :codeReviewInterview")
    int deleteByCodeReviewInterview(@Param("codeReviewInterview") CodeReviewInterview codeReviewInterview);
}
