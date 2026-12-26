package com.samhap.kokomen.member.domain;

import com.samhap.kokomen.global.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

/**
 * 점수는 엔티티로 바꾸지 않는다. 면접을 끝낸 트랜잭션이 점수 컬럼만 바꾸는 UPDATE(MemberService#addScore)로 더한다. 엔티티 변경은 바꾼
 * 컬럼만 UPDATE한다(@DynamicUpdate). 그래서 프로필 수정이 회원을 읽은 뒤 그사이 커밋된 점수를 읽어 둔 값으로 덮지 않는다.
 */
@DynamicUpdate
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "member", indexes = {
        @Index(name = "idx_member_score", columnList = "score")
})
public class Member extends BaseEntity {

    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    private Long id;

    @Column(name = "nickname", length = 255)
    private String nickname;

    @Column(name = "score", nullable = false)
    private Integer score;

    @Column(name = "profile_completed", nullable = false)
    private Boolean profileCompleted;

    public Member(String nickname) {
        this.nickname = nickname;
        this.score = 0;
        this.profileCompleted = false;
    }

    public void updateProfile(String nickname) {
        this.profileCompleted = true;
        this.nickname = nickname;
    }

    public void withdraw() {
        this.nickname = null;
        this.score = 0;
    }

    public boolean isOwner(Long memberId) {
        return this.id.equals(memberId);
    }
}
