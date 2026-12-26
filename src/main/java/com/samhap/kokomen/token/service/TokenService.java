package com.samhap.kokomen.token.service;

import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.InternalServerErrorException;
import com.samhap.kokomen.token.domain.Token;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TokenService {

    public static final int DAILY_FREE_TOKEN_COUNT = 20;

    private final TokenRepository tokenRepository;

    @Transactional
    public void createTokensForNewMember(Long memberId) {
        Token freeToken = new Token(memberId, TokenType.FREE, DAILY_FREE_TOKEN_COUNT);
        Token paidToken = new Token(memberId, TokenType.PAID, 0);
        tokenRepository.save(freeToken);
        tokenRepository.save(paidToken);
    }

    @Transactional
    public void addPaidTokens(Long memberId, int count) {
        int updatedRows = tokenRepository.incrementTokenCountModifying(memberId, TokenType.PAID, count);
        if (updatedRows == 0) {
            throw new InternalServerErrorException("유료 토큰 구매에 실패했습니다. memberId: " + memberId);
        }
    }

    @Transactional
    public void setFreeTokens(Long memberId, int count) {
        Token freeToken = readTokenByMemberIdAndType(memberId, TokenType.FREE);
        freeToken.setTokenCount(count);
    }

    @Transactional
    public void useFreeToken(Long memberId) {
        useTokens(memberId, TokenType.FREE, 1, "사용할 수 있는 토큰이 없습니다.");
    }

    @Transactional
    public void useFreeTokens(Long memberId, int count) {
        useTokens(memberId, TokenType.FREE, count, "사용할 수 있는 토큰이 부족합니다.");
    }

    @Transactional
    public void usePaidToken(Long memberId) {
        useTokens(memberId, TokenType.PAID, 1, "사용할 수 있는 토큰이 없습니다.");
    }

    @Transactional
    public void usePaidTokens(Long memberId, int count) {
        useTokens(memberId, TokenType.PAID, count, "사용할 수 있는 토큰이 부족합니다.");
    }

    /**
     * 읽어 둔 잔액으로 계산한 값을 쓰지 않고 DB에서 조건부로 차감한다. 웹훅·복구의 지급(grantPurchasedTokens)과
     * 일일 무료 토큰 재충전은 token 분산 락 없이 잔액을 바꾸므로, Token을 읽어 고친 값을 커밋 때 쓰면 그 사이
     * 커밋된 변경을 덮어쓴다. 이 UPDATE는 영속성 컨텍스트를 거치지 않으므로, 같은 트랜잭션에서 앞서 읽은 Token의
     * tokenCount는 차감 전 값으로 남는다.
     *
     * <p>token 분산 락은 트랜잭션 밖에서만 잡는다(구매·환불·음성 차감·이력서 차감, 결과 저장 메서드). 그래서 락을 기다리는 동안 DB 잠금을
     * 쥐지 않고, Redis 락과 InnoDB 잠금이 엇갈려 서로 기다리는 일이 없다. 행 잠금 순서는 흐름마다 다음과 같다.
     * <ul>
     *     <li>결과 저장(답변·역질문·리뷰 평가): 결과 행 → 회원 행(마지막 답변의 점수) → 무료 토큰 행(잠금 읽기) → 유료 토큰 행 → 구매 건.
     *     코드 리뷰는 맨 앞에 code_review_interview 행을 잠근다. 음성·이력서 차감도 무료 → 유료 → 구매 건이다.</li>
     *     <li>구매·웹훅·결제 복구 지급: 구매 INSERT(FK 검사로 회원 행 S) → 유료 토큰 행.</li>
     *     <li>환불·관리자 환불은 토큰 락 안에서 구매 건과 유료 토큰 행을 바꿔 결과 저장과 차례로 돈다.</li>
     *     <li>일일 무료 재충전은 락 없이 UPDATE 한 문장으로 무료 토큰을 바꾼다. token.type에 인덱스가 없어 이 문장은 모든 토큰 행(무료·유료)을
     *     PK 순서로 X 잠금한다. 회원마다 무료 행이 유료 행보다 먼저 만들어져(createTokensForNewMember, V17) PK가 작으므로, 무료 → 유료로
     *     잠그는 차감과 순서가 엇갈리지 않는다.</li>
     * </ul>
     */
    private void useTokens(Long memberId, TokenType type, int count, String shortageMessage) {
        if (count <= 0) {
            throw new BadRequestException("사용할 토큰 수는 0보다 커야 합니다.");
        }
        int updatedRows = tokenRepository.decrementTokenCountModifying(memberId, type, count);
        if (updatedRows == 0) {
            throw new BadRequestException(shortageMessage);
        }
    }

    @Transactional
    public void refundPaidTokenCount(Long memberId, int count) {
        int updatedRows = tokenRepository.decrementTokenCountModifying(memberId, TokenType.PAID, count);
        if (updatedRows == 0) {
            throw new InternalServerErrorException("유료 토큰 환불에 실패했습니다. memberId: " + memberId);
        }
    }

    @Transactional(readOnly = true)
    public void validateEnoughTokens(Long memberId, int requiredCount) {
        if (!hasEnoughTokens(memberId, requiredCount)) {
            throw new BadRequestException("토큰 갯수가 부족합니다.");
        }
    }

    @Transactional(readOnly = true)
    public boolean hasEnoughTokens(Long memberId, int requiredCount) {
        return calculateTotalTokenCount(memberId) >= requiredCount;
    }

    private int calculateTotalTokenCount(Long memberId) {
        return readFreeTokenCount(memberId) + readPaidTokenCount(memberId);
    }

    @Transactional(readOnly = true)
    public int readFreeTokenCount(Long memberId) {
        return readTokenByMemberIdAndType(memberId, TokenType.FREE).getTokenCount();
    }

    /**
     * 차감이 무료·유료를 나눌 때 쓴다. 무료 토큰 행을 쓰기 잠금으로 읽어 트랜잭션 스냅숏이 아니라 지금 커밋된 무료 토큰 수를 돌려준다. 일일 무료
     * 재충전은 토큰 락 없이 무료 토큰을 바꾸므로, 결과 저장 트랜잭션이 면접을 읽은 뒤(스냅숏) 커밋된 재충전이나 아직 커밋 전인 재충전을 일반
     * 읽기로 보면 무료 토큰이 있는데도 유료 토큰과 환불할 수 있는 구매를 쓴다. 잠금은 부르는 트랜잭션이 끝날 때 풀린다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int readFreeTokenCountForUpdate(Long memberId) {
        return tokenRepository.findByMemberIdAndTypeForUpdate(memberId, TokenType.FREE)
                .orElseThrow(() -> new BadRequestException("해당 유형의 토큰이 존재하지 않습니다. type: " + TokenType.FREE))
                .getTokenCount();
    }

    @Transactional(readOnly = true)
    public int readPaidTokenCount(Long memberId) {
        return readTokenByMemberIdAndType(memberId, TokenType.PAID).getTokenCount();
    }

    @Transactional(readOnly = true)
    public Token readTokenByMemberIdAndType(Long memberId, TokenType type) {
        return tokenRepository.findByMemberIdAndType(memberId, type)
                .orElseThrow(() -> new BadRequestException("해당 유형의 토큰이 존재하지 않습니다. type: " + type));
    }
}
