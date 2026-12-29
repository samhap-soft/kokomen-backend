package com.samhap.kokomen.interview.repository.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.repository.codereview.dto.CodeReviewInterviewListItem;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CodeReviewInterviewRepository extends JpaRepository<CodeReviewInterview, Long> {

    @EntityGraph(attributePaths = {"interview", "problem"})
    Optional<CodeReviewInterview> findByInterviewId(Long interviewId);

    // code_review_interview 행만 쓰기 잠금으로 읽는다(SELECT ... FOR UPDATE). 문제 행은 여러 면접이 함께 쓰므로 함께 잠그지 않도록
    // 연관을 조인하지 않는다. 면접과 문제는 지연 로딩으로 잠그지 않고 읽는다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT cri FROM CodeReviewInterview cri WHERE cri.interview.id = :interviewId")
    Optional<CodeReviewInterview> findByInterviewIdForUpdate(@Param("interviewId") Long interviewId);

    // 기존 면접 목록 한 페이지의 코드 리뷰 행(문제 제목, 단계, 저장된 꼬리질문 답변 수)을 한 번에 읽는다.
    @Query("""
            SELECT new com.samhap.kokomen.interview.repository.codereview.dto.CodeReviewInterviewListItem(
                cri.interview.id,
                p.title,
                cri.stage,
                COUNT(a.id)
            )
            FROM CodeReviewInterview cri
            JOIN cri.problem p
            LEFT JOIN CodeReviewQuestion q ON q.codeReviewInterview = cri
            LEFT JOIN CodeReviewAnswer a ON a.question = q
            WHERE cri.interview.id IN :interviewIds
            GROUP BY cri.interview.id, p.title, cri.stage
            """)
    List<CodeReviewInterviewListItem> findListItemsByInterviewIdIn(
            @Param("interviewIds") Collection<Long> interviewIds);
}
