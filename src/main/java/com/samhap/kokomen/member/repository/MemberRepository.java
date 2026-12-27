package com.samhap.kokomen.member.repository;

import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.dto.RankingProjection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    @Query(value = """
            SELECT COUNT(*) + 1
            FROM member
            WHERE score > :score
            """, nativeQuery = true)
    long findRankByScore(@Param("score") int score);


    @Query(value = """
                SELECT
                    m.id AS id,
                    m.nickname AS nickname,
                    m.score AS score,
                    COUNT(i.id) AS finishedInterviewCount
                FROM (
                    SELECT id, nickname, score
                    FROM member
                    ORDER BY score DESC, id ASC 
                    LIMIT :limit OFFSET :offset
                ) m
                LEFT JOIN interview i
                    ON i.member_id = m.id AND i.interview_state = 'FINISHED'
                GROUP BY m.id, m.nickname, m.score
                ORDER BY m.score DESC, m.id ASC
            """, nativeQuery = true)
    List<RankingProjection> findRankings(@Param("limit") int limit, @Param("offset") int offset);

    @Query(value = "SELECT COUNT(*) FROM member", nativeQuery = true)
    long countTotalMembers();

    /**
     * 회원 점수에 delta를 더하되 0 아래로는 내려가지 않게 한다(합이 음수면 0). 점수 컬럼만 바꾸고, 지금 커밋된 점수에 더한다. 그래서 같은
     * 트랜잭션 밖에서 커밋된 닉네임·프로필 완료·탈퇴를 덮지 않는다. 바뀐 행 수는 보지 않는다(JDBC useAffectedRows 설정이면 0→0에서 0이다).
     *
     * <p>영속성 컨텍스트를 거치지 않는 UPDATE이고 부르는 즉시 회원 행 쓰기 잠금을 잡는다. 같은 트랜잭션에 회원 엔티티를 올려 두지 않는다.
     */
    @Modifying
    @Query("UPDATE Member m SET m.score = greatest(m.score + :delta, 0) WHERE m.id = :memberId")
    int addScoreModifying(@Param("memberId") Long memberId, @Param("delta") int delta);

    /**
     * 탈퇴한 회원의 닉네임을 지우고 점수를 0으로 둔다. 두 컬럼을 늘 함께 쓴다. 엔티티로 고치면 바꾼 컬럼만 UPDATE하므로(@DynamicUpdate),
     * 탈퇴가 읽어 둔 점수가 0이면 점수 컬럼이 빠져 그사이 면접이 더해 커밋한 점수가 탈퇴한 회원에게 남는다. 영속성 컨텍스트를 거치지 않는다.
     */
    @Modifying
    @Query("UPDATE Member m SET m.nickname = null, m.score = 0 WHERE m.id = :memberId")
    int withdrawModifying(@Param("memberId") Long memberId);
}

