package com.samhap.kokomen.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.BDDMockito.given;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.domain.MemberSocialLogin;
import com.samhap.kokomen.member.domain.SocialProvider;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.member.repository.MemberSocialLoginRepository;
import com.samhap.kokomen.member.service.MemberService;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class AuthServiceTest extends BaseTest {

    private static final Duration CONCURRENT_TASK_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private AuthService authService;
    @Autowired
    private MemberService memberService;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private MemberSocialLoginRepository memberSocialLoginRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void 이미_가입한_회원일지라도_프로필_완성을_못했다면_profileCompleted가_false이다() {
        // given
        Long kakaoId = 1L;
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        memberSocialLoginRepository.save(new MemberSocialLogin(member, SocialProvider.KAKAO, String.valueOf(kakaoId)));

        // when
        Member readMember = memberService.readBySocialLogin(SocialProvider.KAKAO, String.valueOf(kakaoId));

        // then
        assertThat(readMember.getProfileCompleted()).isFalse();
    }

    @Test
    void 구글_소셜로그인_회원도_프로필_완성을_못했다면_profileCompleted가_false이다() {
        // given
        String googleId = "123456789";
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        memberSocialLoginRepository.save(new MemberSocialLogin(member, SocialProvider.GOOGLE, googleId));

        // when
        Member readMember = memberService.readBySocialLogin(SocialProvider.GOOGLE, googleId);

        // then
        assertThat(readMember.getProfileCompleted()).isFalse();
    }

    /**
     * 탈퇴는 회원을 읽고 카카오 연동을 해제(HTTP)한 뒤 닉네임과 점수를 지운다. 연동을 해제하는 사이 다른 트랜잭션이 끝낸 면접의 점수를 더해
     * 커밋할 수 있다. 탈퇴가 읽어 둔 점수(0)와 지울 점수(0)를 견주어 점수 컬럼을 UPDATE에서 빼면, 그 점수가 탈퇴한 회원에게 남아 랭킹에
     * 보인다. 연동 해제 목이 점수를 더하는 트랜잭션을 다른 스레드에서 커밋시킨 뒤 돌아가게 해 순서를 정한다.
     */
    @Test
    void 탈퇴가_회원을_읽은_뒤_연동을_해제하는_사이_더해진_점수도_지운다() throws Exception {
        // given
        Long kakaoId = 1L;
        Member member = memberRepository.save(MemberFixtureBuilder.builder().score(0).build());
        memberSocialLoginRepository.save(new MemberSocialLogin(member, SocialProvider.KAKAO, String.valueOf(kakaoId)));
        ExecutorService scorer = Executors.newSingleThreadExecutor();
        AtomicInteger scoreBeforeWithdraw = new AtomicInteger(-1);
        try {
            // 점수는 탈퇴 트랜잭션 밖(점수를 더한 스레드)에서 커밋 뒤에 읽어, 탈퇴가 쓰기 전에 30이 커밋됐는지 본다.
            given(kakaoOAuthClient.unlinkKakaoUser(kakaoId)).willAnswer(invocation -> {
                scoreBeforeWithdraw.set(scorer.submit(() -> {
                    transactionTemplate.executeWithoutResult(status -> memberService.addScore(member.getId(), 30));
                    return memberRepository.findById(member.getId()).orElseThrow().getScore();
                }).get(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS));
                return null;
            });

            // when
            authService.withdraw(new MemberAuth(member.getId()));
        } finally {
            scorer.shutdown();
            if (!scorer.awaitTermination(CONCURRENT_TASK_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                scorer.shutdownNow();
            }
        }

        // then
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        assertAll(
                () -> assertThat(scoreBeforeWithdraw.get()).isEqualTo(30),
                () -> assertThat(reloaded.getNickname()).isNull(),
                () -> assertThat(reloaded.getScore()).isZero(),
                () -> assertThat(memberSocialLoginRepository.findByMember_Id(member.getId())).isEmpty()
        );
    }
}
