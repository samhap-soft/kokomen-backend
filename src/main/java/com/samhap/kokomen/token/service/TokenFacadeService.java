package com.samhap.kokomen.token.service;

import com.samhap.kokomen.global.annotation.DistributedLock;
import com.samhap.kokomen.global.aop.DistributedLockAspect;
import com.samhap.kokomen.global.exception.BadRequestException;
import org.springframework.dao.DataIntegrityViolationException;
import com.samhap.kokomen.payment.service.PaymentFacadeService;
import com.samhap.kokomen.payment.service.dto.CancelRequest;
import com.samhap.kokomen.payment.service.dto.ConfirmRequest;
import com.samhap.kokomen.payment.service.dto.PaymentResponse;
import com.samhap.kokomen.product.domain.TokenProduct;
import com.samhap.kokomen.token.domain.RefundReasonCode;
import com.samhap.kokomen.token.domain.Token;
import com.samhap.kokomen.token.domain.TokenPurchase;
import com.samhap.kokomen.token.domain.TokenPurchaseState;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.dto.TokenPurchaseRequest;
import com.samhap.kokomen.token.dto.TokenPurchaseResponse;
import com.samhap.kokomen.token.dto.TokenPurchaseResponses;
import com.samhap.kokomen.token.dto.TokenRefundRequest;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class TokenFacadeService {

    /**
     * 회원 단위 토큰 락(@DistributedLock)의 prefix. 구매·환불·차감과 결과 저장 메서드가 같은 락을 잡는다. 트랜잭션 안 차감은 이 prefix로
     * 같은 RLock을 찾아 지금 스레드가 쥐고 있는지 본다. 한쪽만 바뀌면 서로 다른 락을 잡아 상호 배제가 조용히 깨진다.
     */
    public static final String TOKEN_LOCK_PREFIX = "token";

    private static final String ADMIN_REFUND_REASON_PREFIX = "[관리자 취소] ";

    private final TokenService tokenService;
    private final TokenPurchaseService tokenPurchaseService;
    private final PaymentFacadeService paymentFacadeService;
    private final ObjectMapper objectMapper;
    private final RedissonClient redissonClient;

    @DistributedLock(prefix = TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void purchaseTokens(Long memberId, TokenPurchaseRequest request) {
        int tokenCount = getTokenCountFromProductName(request.productName());
        long totalAmount = request.price();

        validateTokenPrice(request);
        log.info("토큰 구매 요청 - memberId: {}, paymentKey: {}, tokenCount: {}, amount: {}", memberId, request.paymentKey(),
                tokenCount, totalAmount);

        ConfirmRequest confirmRequest = request.toPaymentConfirmRequest(memberId, objectMapper);
        PaymentResponse paymentResponse = paymentFacadeService.confirmPayment(confirmRequest);

        if (tokenPurchaseService.existsByPaymentKey(request.paymentKey())) {
            log.info("토큰이 이미 지급됨 (웹훅 처리) - memberId: {}, paymentKey: {}", memberId, request.paymentKey());
            return;
        }

        TokenPurchase tokenPurchase = request.toTokenPurchase(memberId, paymentResponse.method(),
                getEasyPayProvider(paymentResponse));
        try {
            grantPurchasedTokens(tokenPurchase, tokenCount);
        } catch (DataIntegrityViolationException e) {
            log.info("토큰이 이미 지급됨 (race condition) - memberId: {}, paymentKey: {}", memberId, request.paymentKey());
            return;
        }
        paymentFacadeService.completePayment(request.paymentKey());

        log.info("토큰 구매 완료 - memberId: {}, paymentKey: {}, 증가된 토큰: {}", memberId, request.paymentKey(), tokenCount);
    }

    private int getTokenCountFromProductName(String productName) {
        TokenProduct product = TokenProduct.valueOf(productName);
        return product.getTokenCount();
    }

    private static String getEasyPayProvider(PaymentResponse paymentResponse) {
        if (paymentResponse.easyPay() != null) {
            return paymentResponse.easyPay().provider();
        }
        return null;
    }

    private void validateTokenPrice(TokenPurchaseRequest request) {
        String productName = request.productName();
        long totalAmount = request.price();

        try {
            TokenProduct product = TokenProduct.valueOf(productName);
            long expectedPrice = product.getPrice();

            if (totalAmount != expectedPrice) {
                throw new BadRequestException(String.format("총 금액이 올바르지 않습니다. 예상 금액: %d원, 요청된 금액: %d원",
                        expectedPrice, totalAmount));
            }
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("올바르지 않은 상품명입니다. 유효한 상품: TOKEN_10, TOKEN_20, TOKEN_50, TOKEN_100, TOKEN_200");
        }
    }

    @DistributedLock(prefix = TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void useToken(Long memberId) {
        if (tokenService.readFreeTokenCount(memberId) > 0) {
            tokenService.useFreeToken(memberId);
            return;
        }

        if (tokenService.readPaidTokenCount(memberId) > 0) {
            tokenService.usePaidToken(memberId);
            tokenPurchaseService.usePaidToken(memberId);
            return;
        }

        throw new BadRequestException("토큰을 이미 모두 소진하였습니다.");
    }

    /**
     * 토큰 락을 잡고 새 트랜잭션에서 차감한 뒤 커밋하고 락을 푼다. 결과를 먼저 커밋한 뒤 트랜잭션 밖에서 차감하는 곳(음성 질문 토큰, 이력서
     * 분석) 전용이다. 트랜잭션 안에서 부르지 않는다. 바깥 트랜잭션이 롤백돼도 차감은 돌아오지 않고, 두 번째 연결이 바깥 트랜잭션이 쥔 잠금을
     * 기다리다 멈출 수 있다. 결과 저장과 함께 차감하려면 {@link #useTokensInCurrentTransaction}을 쓴다.
     */
    @DistributedLock(prefix = TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void useTokens(Long memberId, int count) {
        deductTokens(memberId, count);
    }

    /**
     * 결과 저장 트랜잭션 안에서 토큰을 차감한다. 결과와 차감이 한 커밋이라 커밋이 실패하면 둘 다 남지 않고, 롤백된 저장은 유료 구매를 건드리지
     * 않는다. 부르는 저장 메서드는 트랜잭션보다 먼저 이 회원의 토큰 락(@DistributedLock(prefix = {@value #TOKEN_LOCK_PREFIX}))을 잡고,
     * 락은 커밋 뒤에 풀린다. 그래서 다음 락 보유자(구매·환불·다른 차감)는 커밋된 잔액과 구매 건을 읽는다.
     *
     * <p>지금 스레드가 그 락을 쥐고 있는지 차감 전에 한 번, 커밋 직전(beforeCommit)에 한 번 더 본다. 쥐지 않았으면 차감·커밋하지 않고
     * 실패해 롤백한다. 두 번째 확인은 저장 메서드를 바깥 트랜잭션 안에서 불러 락이 커밋 전에 풀린 경우와 워치독이 갱신하지 못해 락이 만료된
     * 경우를 거른다. 마지막 flush와 COMMIT 사이에 만료되는 경우는 남는다. 확인은 Redis 명령이고 그동안 이 트랜잭션은 쓴 행의 잠금(유료로
     * 차감해도 잠금 읽기로 본 무료 토큰 행 포함)을 쥔다.
     *
     * @throws IllegalStateException 지금 스레드가 이 회원의 토큰 락을 쥐고 있지 않다
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void useTokensInCurrentTransaction(Long memberId, int count) {
        RLock tokenLock = redissonClient.getLock(DistributedLockAspect.createLockKey(TOKEN_LOCK_PREFIX, memberId));
        verifyTokenLockHeld(tokenLock, memberId);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                verifyTokenLockHeld(tokenLock, memberId);
            }
        });
        deductTokens(memberId, count);
    }

    private static void verifyTokenLockHeld(RLock tokenLock, Long memberId) {
        if (!tokenLock.isHeldByCurrentThread()) {
            throw new IllegalStateException("토큰 락 없이 트랜잭션 안에서 토큰을 차감하려 했습니다. memberId: " + memberId);
        }
    }

    // useTokens와 useTokensInCurrentTransaction의 본문이다. 두 공개 메서드는 서로 부르지 않는다(같은 빈 안에서 부르면 프록시를 거치지
    // 않아 락과 트랜잭션 전파가 빠진다). 무료·유료는 지금 커밋된 무료 토큰 수(잠금 읽기)로 나눈다. 토큰 락이 덮지 않는 일일 무료 재충전을
    // 트랜잭션 스냅숏으로 놓치면 무료 토큰이 있는데도 유료 토큰을 쓴다. 이 트랜잭션에서 무료 토큰 행을 처음 읽는 곳이어야 한다(Hibernate는 이미
    // 올라온 엔티티의 옛 값을 돌려준다). 유료 토큰 수와 구매 목록은 스냅숏으로 읽는다. 스냅숏 뒤에 커밋된 지급만 남았으면 "토큰 갯수가
    // 부족합니다."로 롤백될 수는 있어도, 무료 대신 유료를 쓰지는 않는다.
    private void deductTokens(Long memberId, int count) {
        int freeTokenCount = tokenService.readFreeTokenCountForUpdate(memberId);
        int paidTokenCount = tokenService.readPaidTokenCount(memberId);

        if (freeTokenCount + paidTokenCount < count) {
            throw new BadRequestException("토큰 갯수가 부족합니다.");
        }

        int tokensFromFree = Math.min(count, freeTokenCount);
        int tokensFromPaid = count - tokensFromFree;

        if (tokensFromFree > 0) {
            tokenService.useFreeTokens(memberId, tokensFromFree);
        }

        if (tokensFromPaid > 0) {
            tokenService.usePaidTokens(memberId, tokensFromPaid);
            tokenPurchaseService.usePaidTokens(memberId, tokensFromPaid);
        }
    }

    @DistributedLock(prefix = TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refundTokens(Long memberId, Long tokenPurchaseId, TokenRefundRequest request) {
        TokenPurchase tokenPurchase = tokenPurchaseService.readTokenPurchaseById(tokenPurchaseId);

        if (tokenPurchase.isNotOwnedBy(memberId)) {
            throw new BadRequestException("본인의 토큰 구매 내역만 환불할 수 있습니다.");
        }

        validateRefundable(tokenPurchase);

        RefundReasonCode refundReasonCode = request.refundReasonCode();
        refundReasonCode.validateRefundReasonText(request.refundReasonText());

        int refundTokenCount = tokenPurchase.getPurchaseCount();
        String paymentKey = tokenPurchase.getPaymentKey();

        String refundReasonText = refundReasonCode.getRefundReason(request.refundReasonText());
        log.info(
                "토큰 환불 요청 - memberId: {}, tokenPurchaseId: {}, paymentKey: {}, refundTokenCount: {}, refundReasonCode: {}, refundReasonText: {}",
                memberId, tokenPurchaseId, paymentKey, refundTokenCount, refundReasonCode, refundReasonText);

        refund(memberId, tokenPurchase, new CancelRequest(paymentKey, refundReasonText), refundReasonCode,
                request.refundReasonText());

        log.info("토큰 환불 완료 - memberId: {}, tokenPurchaseId: {}, 차감된 토큰: {}", memberId, tokenPurchaseId,
                refundTokenCount);
    }

    /**
     * 관리자 결제 취소도 사용자 환불과 같은 규칙(미사용 구매만, 토스 취소 → 구매 내역 환불 → 유료 토큰 회수)을 따른다.
     * 토큰이 지급되기 전이라 구매 내역이 없는 결제는 결제만 취소한다.
     */
    @DistributedLock(prefix = TOKEN_LOCK_PREFIX, key = "#memberId")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refundTokensByAdmin(Long memberId, CancelRequest cancelRequest) {
        String paymentKey = cancelRequest.paymentKey();
        Optional<TokenPurchase> foundTokenPurchase = tokenPurchaseService.findTokenPurchaseByPaymentKey(paymentKey);
        if (foundTokenPurchase.isEmpty()) {
            log.info("관리자 결제 취소 - 지급된 토큰 없음, memberId: {}, paymentKey: {}", memberId, paymentKey);
            paymentFacadeService.cancelPayment(cancelRequest);
            return;
        }

        TokenPurchase tokenPurchase = foundTokenPurchase.get();
        validateRefundable(tokenPurchase);

        int refundTokenCount = tokenPurchase.getPurchaseCount();
        log.info("관리자 토큰 환불 요청 - memberId: {}, tokenPurchaseId: {}, paymentKey: {}, refundTokenCount: {}",
                memberId, tokenPurchase.getId(), paymentKey, refundTokenCount);

        refund(memberId, tokenPurchase, cancelRequest, RefundReasonCode.OTHER,
                ADMIN_REFUND_REASON_PREFIX + cancelRequest.cancelReason());

        log.info("관리자 토큰 환불 완료 - memberId: {}, tokenPurchaseId: {}, 차감된 토큰: {}", memberId,
                tokenPurchase.getId(), refundTokenCount);
    }

    private void validateRefundable(TokenPurchase tokenPurchase) {
        if (tokenPurchase.isNotRefundable()) {
            throw new BadRequestException("환불 불가능한 상태입니다. 환불 가능한 토큰은 사용하지 않은 상태여야 합니다.");
        }
    }

    private void refund(Long memberId, TokenPurchase tokenPurchase, CancelRequest cancelRequest,
                        RefundReasonCode refundReasonCode, String refundReasonText) {
        paymentFacadeService.cancelPayment(cancelRequest);

        tokenPurchaseService.refundTokenPurchase(tokenPurchase, refundReasonCode, refundReasonText);
        tokenService.refundPaidTokenCount(memberId, tokenPurchase.getPurchaseCount());
    }

    @Transactional(readOnly = true)
    public boolean existsByPaymentKey(String paymentKey) {
        return tokenPurchaseService.existsByPaymentKey(paymentKey);
    }

    @Transactional
    public void grantPurchasedTokens(TokenPurchase tokenPurchase, int tokenCount) {
        tokenPurchaseService.saveTokenPurchase(tokenPurchase);
        tokenService.addPaidTokens(tokenPurchase.getMemberId(), tokenCount);
    }

    public void createTokensForNewMember(Long memberId) {
        tokenService.createTokensForNewMember(memberId);
    }

    @Transactional(readOnly = true)
    public void validateEnoughTokens(Long memberId, int requiredCount) {
        tokenService.validateEnoughTokens(memberId, requiredCount);
    }

    @Transactional(readOnly = true)
    public Token readTokenByMemberIdAndType(Long memberId, TokenType type) {
        return tokenService.readTokenByMemberIdAndType(memberId, type);
    }

    @Transactional(readOnly = true)
    public TokenPurchaseResponses readMyTokenPurchases(Long memberId, TokenPurchaseState state, Pageable pageable) {
        Page<TokenPurchase> tokenPurchasePage = tokenPurchaseService.findTokenPurchasesByMemberId(memberId, state,
                pageable);
        List<TokenPurchaseResponse> tokenPurchases = tokenPurchasePage.stream()
                .map(TokenPurchaseResponse::from)
                .toList();

        long totalPageCount = tokenPurchasePage.getTotalPages();
        return TokenPurchaseResponses.from(tokenPurchases, totalPageCount);
    }
}
