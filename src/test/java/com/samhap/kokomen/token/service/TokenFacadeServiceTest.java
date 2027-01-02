package com.samhap.kokomen.token.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.samhap.kokomen.global.BaseTest;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewRaceTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenPurchaseFixtureBuilder;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.member.service.MemberSchedulerService;
import com.samhap.kokomen.payment.domain.PaymentType;
import com.samhap.kokomen.payment.domain.TosspaymentsStatus;
import com.samhap.kokomen.payment.external.dto.TosspaymentsPaymentResponse;
import com.samhap.kokomen.product.domain.TokenProduct;
import com.samhap.kokomen.token.domain.Token;
import com.samhap.kokomen.token.domain.TokenPurchase;
import com.samhap.kokomen.token.domain.TokenPurchaseState;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.dto.TokenPurchaseRequest;
import com.samhap.kokomen.token.dto.TokenPurchaseResponses;
import com.samhap.kokomen.token.repository.TokenPurchaseRepository;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

class TokenFacadeServiceTest extends BaseTest {

    private static final String TOKEN_TABLE = "token";

    @Autowired
    private TokenFacadeService tokenFacadeService;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenPurchaseRepository tokenPurchaseRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private MemberSchedulerService memberSchedulerService;
    @Autowired
    private CodeReviewRaceTestSupport raceTestSupport;

    @Test
    void FREE_토큰이_있을_때_FREE_토큰을_사용한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Token freeToken = tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.FREE)
                .tokenCount(5)
                .build());
        Token paidToken = tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.PAID)
                .tokenCount(10)
                .build());

        // when
        tokenFacadeService.useTokens(member.getId(), 1);

        // then
        Token updatedFreeToken = tokenRepository.findById(freeToken.getId()).get();
        Token updatedPaidToken = tokenRepository.findById(paidToken.getId()).get();

        assertThat(updatedFreeToken.getTokenCount()).isEqualTo(4);
        assertThat(updatedPaidToken.getTokenCount()).isEqualTo(10); // 변화 없음
    }

    @Test
    void FREE_토큰이_없고_PAID_토큰이_있을_때_PAID_토큰을_사용한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Token freeToken = tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.FREE)
                .tokenCount(0)
                .build());
        Token paidToken = tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.PAID)
                .tokenCount(5)
                .build());
        TokenPurchase tokenPurchase = tokenPurchaseRepository.save(
                TokenPurchaseFixtureBuilder.builder().memberId(member.getId()).build());

        // when
        tokenFacadeService.useTokens(member.getId(), 1);

        // then
        Token updatedFreeToken = tokenRepository.findById(freeToken.getId()).get();
        Token updatedPaidToken = tokenRepository.findById(paidToken.getId()).get();
        TokenPurchase updatedTokenPurchase = tokenPurchaseRepository.findById(tokenPurchase.getId()).get();

        assertThat(updatedFreeToken.getTokenCount()).isZero(); // 변화 없음
        assertThat(updatedPaidToken.getTokenCount()).isEqualTo(4);
        // 유료 토큰을 쓴 만큼 구매 건도 줄고, 한 번이라도 쓴 구매 건은 환불할 수 없다(REFUNDABLE → USABLE)
        assertThat(updatedTokenPurchase.getRemainingCount()).isEqualTo(tokenPurchase.getRemainingCount() - 1);
        assertThat(updatedTokenPurchase.getState()).isEqualTo(TokenPurchaseState.USABLE);
    }

    // 결과 저장과 함께 차감하는 메서드는 저장 메서드가 트랜잭션보다 먼저 잡은 이 회원의 토큰 락 안에서만 부른다. 락 없이 부르면 커밋 전의
    // 잔액을 다른 락 보유자(구매·환불·다른 차감)가 읽을 수 있으므로 차감하기 전에 그 호출이 실패한다(커밋 직전 확인까지 가지 않는다).
    @Test
    void 토큰_락_없이_트랜잭션_안_차감을_부르면_실패한다() {
        // given
        Member member = saveMemberWithFreeTokens(5);
        AtomicReference<Throwable> thrownByCall = new AtomicReference<>();

        // when
        catchThrowable(() -> transactionTemplate.executeWithoutResult(status -> thrownByCall.set(
                catchThrowable(() -> tokenFacadeService.useTokensInCurrentTransaction(member.getId(), 1)))));

        // then
        assertAll(
                () -> assertThat(thrownByCall.get()).isInstanceOf(IllegalStateException.class),
                () -> assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(5)
        );
    }

    // 트랜잭션 안 차감은 부른 쪽 트랜잭션과 함께 커밋돼야 한다. 트랜잭션 없이 부르면 새로 열지 않고 실패한다.
    @Test
    void 트랜잭션_밖에서_부르면_IllegalTransactionStateException이다() {
        // given
        Member member = saveMemberWithFreeTokens(5);

        // when & then
        assertThatThrownBy(() -> tokenFacadeService.useTokensInCurrentTransaction(member.getId(), 1))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(readTokenCount(member, TokenType.FREE)).isEqualTo(5);
    }

    @Test
    void FREE_토큰과_PAID_토큰이_모두_없을_때_예외가_발생한다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.FREE)
                .tokenCount(0)
                .build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.PAID)
                .tokenCount(0)
                .build());

        // when & then
        assertThatThrownBy(() -> tokenFacadeService.useTokens(member.getId(), 1))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("토큰 갯수가 부족합니다.");
    }

    @Test
    void 데이터가_페이지_크기로_나누어떨어질_때_총_페이지_수가_정확히_계산된다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());

        // 10개의 토큰 구매 내역 생성
        for (int i = 0; i < 10; i++) {
            tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                    .memberId(member.getId())
                    .totalAmount(TokenProduct.TOKEN_10.getPrice())
                    .productName(TokenProduct.TOKEN_10.name())
                    .count(TokenProduct.TOKEN_10.getTokenCount())
                    .remainingCount(TokenProduct.TOKEN_10.getTokenCount())
                    .state(TokenPurchaseState.REFUNDABLE)
                    .build());
        }

        Pageable pageable = PageRequest.of(0, 5); // 페이지 크기 5

        // when
        TokenPurchaseResponses result = tokenFacadeService.readMyTokenPurchases(member.getId(), null, pageable);

        // then
        assertThat(result.totalPageCount()).isEqualTo(2L); // 10개 데이터, 5개씩 → 2페이지
        assertThat(result.tokenPurchases()).hasSize(5); // 첫 번째 페이지는 5개
    }

    @Test
    void 데이터가_페이지_크기로_나누어떨어지지_않을_때_총_페이지_수가_정확히_계산된다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());

        // 7개의 토큰 구매 내역 생성
        for (int i = 0; i < 7; i++) {
            tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                    .memberId(member.getId())
                    .totalAmount(TokenProduct.TOKEN_10.getPrice())
                    .productName(TokenProduct.TOKEN_10.name())
                    .count(TokenProduct.TOKEN_10.getTokenCount())
                    .remainingCount(TokenProduct.TOKEN_10.getTokenCount())
                    .state(TokenPurchaseState.REFUNDABLE)
                    .build());
        }

        Pageable pageable = PageRequest.of(0, 3); // 페이지 크기 3

        // when
        TokenPurchaseResponses result = tokenFacadeService.readMyTokenPurchases(member.getId(), null, pageable);

        // then
        assertThat(result.totalPageCount()).isEqualTo(3L); // 7개 데이터, 3개씩 → 3페이지 (3+3+1)
        assertThat(result.tokenPurchases()).hasSize(3); // 첫 번째 페이지는 3개
    }

    @Test
    void 데이터가_페이지_크기보다_적을_때_총_페이지_수가_1이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());

        // 3개의 토큰 구매 내역 생성
        for (int i = 0; i < 3; i++) {
            tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                    .memberId(member.getId())
                    .totalAmount(TokenProduct.TOKEN_10.getPrice())
                    .productName(TokenProduct.TOKEN_10.name())
                    .count(TokenProduct.TOKEN_10.getTokenCount())
                    .remainingCount(TokenProduct.TOKEN_10.getTokenCount())
                    .state(TokenPurchaseState.REFUNDABLE)
                    .build());
        }

        Pageable pageable = PageRequest.of(0, 10); // 페이지 크기 10

        // when
        TokenPurchaseResponses result = tokenFacadeService.readMyTokenPurchases(member.getId(), null, pageable);

        // then
        assertThat(result.totalPageCount()).isEqualTo(1L); // 3개 데이터, 10개씩 → 1페이지
        assertThat(result.tokenPurchases()).hasSize(3); // 모든 데이터가 첫 번째 페이지에
    }

    @Test
    void 데이터가_없을_때_총_페이지_수가_0이다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        // 토큰 구매 내역을 생성하지 않음

        Pageable pageable = PageRequest.of(0, 10);

        // when
        TokenPurchaseResponses result = tokenFacadeService.readMyTokenPurchases(member.getId(), null, pageable);

        // then
        assertThat(result.totalPageCount()).isZero(); // 데이터 없음 → 0페이지
        assertThat(result.tokenPurchases()).isEmpty(); // 빈 리스트
    }

    @Test
    void 같은_paymentKey로_두_번_구매해도_토큰은_한_번만_지급되고_구매_내역도_하나만_생성된다() {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId())
                .type(TokenType.PAID)
                .tokenCount(0)
                .build());
        when(tosspaymentsClient.confirmPayment(any(), any())).thenReturn(createSuccessTossResponse());

        TokenPurchaseRequest request = new TokenPurchaseRequest(
                "payment_key",
                "order_id",
                TokenProduct.TOKEN_10.getPrice(),
                TokenProduct.TOKEN_10.getOrderName(),
                TokenProduct.TOKEN_10.name()
        );

        tokenFacadeService.purchaseTokens(member.getId(), request);
        tokenFacadeService.purchaseTokens(member.getId(), request);

        Token paidToken = tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).get();
        assertThat(paidToken.getTokenCount()).isEqualTo(TokenProduct.TOKEN_10.getTokenCount());
        assertThat(tokenPurchaseRepository.findAll()).hasSize(1);
        verify(tosspaymentsClient, times(1)).confirmPayment(any(), any());
    }

    private TosspaymentsPaymentResponse createSuccessTossResponse() {
        return new TosspaymentsPaymentResponse(
                "payment_key", PaymentType.NORMAL, "order_id", TokenProduct.TOKEN_10.getOrderName(),
                "tvivarepublica", "KRW", "카드", TokenProduct.TOKEN_10.getPrice(), TokenProduct.TOKEN_10.getPrice(),
                TosspaymentsStatus.DONE, LocalDateTime.now(), LocalDateTime.now(),
                "transaction_key", 9091L, 909L, 0L, 0L, true,
                "{}", null, null, null, "KR", null, null
        );
    }

    @Test
    void 상태_필터링과_페이징이_함께_동작할_때_총_페이지_수가_정확히_계산된다() {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());

        // REFUNDABLE 상태 5개, USABLE 상태 3개 생성
        for (int i = 0; i < 5; i++) {
            tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                    .memberId(member.getId())
                    .totalAmount(TokenProduct.TOKEN_10.getPrice())
                    .productName(TokenProduct.TOKEN_10.name())
                    .count(TokenProduct.TOKEN_10.getTokenCount())
                    .remainingCount(TokenProduct.TOKEN_10.getTokenCount())
                    .state(TokenPurchaseState.REFUNDABLE)
                    .build());
        }

        for (int i = 0; i < 3; i++) {
            tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                    .memberId(member.getId())
                    .totalAmount(TokenProduct.TOKEN_20.getPrice())
                    .productName(TokenProduct.TOKEN_20.name())
                    .count(TokenProduct.TOKEN_20.getTokenCount())
                    .remainingCount(TokenProduct.TOKEN_20.getTokenCount() - 5)
                    .state(TokenPurchaseState.USABLE)
                    .build());
        }

        Pageable pageable = PageRequest.of(0, 3); // 페이지 크기 3

        // when - REFUNDABLE 상태만 필터링
        TokenPurchaseResponses result = tokenFacadeService.readMyTokenPurchases(member.getId(),
                TokenPurchaseState.REFUNDABLE, pageable);

        // then
        assertThat(result.totalPageCount()).isEqualTo(2L); // REFUNDABLE 5개, 3개씩 → 2페이지
        assertThat(result.tokenPurchases()).hasSize(3); // 첫 번째 페이지는 3개
        assertThat(result.tokenPurchases()).allMatch(purchase -> purchase.state().equals("환불 가능")); // 모두 REFUNDABLE 상태
    }

    /**
     * 자정 무료 토큰 재충전은 토큰 락 없이 한 문장으로 무료 토큰 행 전체를 바꾼다. token.type에는 인덱스가 없어 그 UPDATE는 모든 토큰 행(무료·유료)을
     * PK 순서로 X 잠금한 채 커밋을 기다린다. 그사이 차감이 무료 토큰을 일반 읽기로 보면 커밋 전 값(0)이라 유료로 가고, 유료 행 잠금을 기다렸다가
     * 재충전이 커밋한 뒤에 유료 토큰과 환불할 수 있던 구매를 쓴다. 무료 토큰을 잠금 읽기로 보면 재충전 커밋을 기다렸다가 재충전한 무료 토큰을 쓴다.
     * 재충전 트랜잭션을 UPDATE 직후에 세우고, 차감이 토큰 행 잠금을 기다리기 시작하면(또는 끝나면) 재충전을 커밋시킨다.
     */
    @Test
    void 자정_무료_토큰_재충전이_커밋되기_전에_차감하면_재충전한_무료_토큰을_쓴다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(0).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(1).build());
        TokenPurchase refundablePurchase = tokenPurchaseRepository.save(TokenPurchaseFixtureBuilder.builder()
                .memberId(member.getId()).purchaseCount(1).state(TokenPurchaseState.REFUNDABLE).build());
        CountDownLatch recharged = new CountDownLatch(1);
        CountDownLatch commitRecharge = new CountDownLatch(1);
        ExecutorService recharger = Executors.newSingleThreadExecutor();
        ExecutorService charger = Executors.newSingleThreadExecutor();
        try {
            Future<?> recharging = recharger.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                memberSchedulerService.rechargeDailyFreeToken();
                recharged.countDown();
                awaitLatch(commitRecharge);
            }));
            assertThat(recharged.await(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();

            // when
            Future<?> charging = charger.submit(() -> tokenFacadeService.useTokens(member.getId(), 1));
            raceTestSupport.awaitDoneOrRowLockWait(charging, TOKEN_TABLE);
            commitRecharge.countDown();
            recharging.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            charging.get(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            // 단언이 중간에 실패해도 재충전을 끝내고 두 작업이 끝나기를 기다려, 다음 테스트의 TRUNCATE가 잠금에 막히지 않게 한다.
            commitRecharge.countDown();
            shutdownAndAwait(recharger);
            shutdownAndAwait(charger);
        }

        // then
        TokenPurchase reloadedPurchase = tokenPurchaseRepository.findById(refundablePurchase.getId()).orElseThrow();
        assertAll(
                () -> assertThat(readTokenCount(member, TokenType.FREE))
                        .isEqualTo(TokenService.DAILY_FREE_TOKEN_COUNT - 1),
                () -> assertThat(readTokenCount(member, TokenType.PAID)).isOne(),
                () -> assertThat(reloadedPurchase.getRemainingCount()).isOne(),
                () -> assertThat(reloadedPurchase.isRefundable()).isTrue()
        );
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("기다리던 신호가 오지 않았습니다.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void shutdownAndAwait(ExecutorService executor) throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(CodeReviewRaceTestSupport.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
            executor.shutdownNow();
        }
    }

    private Member saveMemberWithFreeTokens(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private int readTokenCount(Member member, TokenType type) {
        return tokenRepository.findByMemberIdAndType(member.getId(), type).orElseThrow().getTokenCount();
    }
}
