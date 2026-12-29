package com.samhap.kokomen.token.repository;

import com.samhap.kokomen.token.domain.Token;
import com.samhap.kokomen.token.domain.TokenType;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TokenRepository extends JpaRepository<Token, Long> {

    Optional<Token> findByMemberIdAndType(Long memberId, TokenType type);

    /**
     * 토큰 행을 쓰기 잠금으로 읽는다(SELECT ... FOR UPDATE). 트랜잭션 스냅숏이 아니라 지금 커밋된 값을 읽고, 커밋 전인 다른 트랜잭션의 변경은
     * 그 커밋을 기다린다. 영속성 컨텍스트에 같은 Token이 이미 있으면 Hibernate는 잠그기만 하고 그 엔티티의 옛 값을 돌려주므로, 그 트랜잭션에서
     * 이 행을 처음 읽을 때 부른다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Token t WHERE t.memberId = :memberId AND t.type = :type")
    Optional<Token> findByMemberIdAndTypeForUpdate(@Param("memberId") Long memberId, @Param("type") TokenType type);

    @Modifying
    @Query("""
            UPDATE Token t 
            SET t.tokenCount = t.tokenCount + :count 
            WHERE t.memberId = :memberId 
            AND t.type = :type
            """)
    int incrementTokenCountModifying(@Param("memberId") Long memberId, @Param("type") TokenType type, @Param("count") int count);

    @Modifying
    @Query("""
            UPDATE Token t 
            SET t.tokenCount = t.tokenCount - :count 
            WHERE t.memberId = :memberId 
            AND t.type = :type
            AND t.tokenCount >= :count
            """)
    int decrementTokenCountModifying(@Param("memberId") Long memberId, @Param("type") TokenType type, @Param("count") int count);

    @Modifying
    @Query("""
            UPDATE Token t 
            SET t.tokenCount = :tokenCount 
            WHERE t.type = :type
            """)
    int updateAllMembersFreeTokens(@Param("tokenCount") int tokenCount, @Param("type") TokenType type);
}
