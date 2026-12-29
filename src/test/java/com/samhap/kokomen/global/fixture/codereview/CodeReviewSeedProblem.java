package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * V60 시드 문제(목 `mock-handlers.js`의 "주문 생성 API 추가")의 값. 코드와 설명은 목에서 바이트 그대로 뽑은 테스트 리소스
 * (codereview/order-service-*.txt)를 읽는다. 시드 테스트는 이 값과 DB 행을 비교하고, 앱 테스트는 이 값으로 문제를 저장한다.
 */
public final class CodeReviewSeedProblem {

    public static final String CODE = "CREATE_ORDER_API";
    public static final String TITLE = "주문 생성 API 추가";
    public static final String FILE_NAME = "OrderService.java";
    public static final String DIFFICULTY_COMMENT = "BASIC 기준으로는 트랜잭션과 쿠폰 검증처럼 요구사항과 코드를 비교해서 찾을 수 있는 "
            + "버그를 찾기를 기대합니다. 동시성 문제는 놓치기 쉬우므로 꼬리질문으로 다시 확인합니다.";
    public static final String SOURCE_CODE = readResource("codereview/order-service-code.txt");
    public static final String DESCRIPTION = readResource("codereview/order-service-description.txt");
    public static final String SOURCE_CODE_SHA256 = "a36f40c59f161d8ed4c7ec77b0942fd2916416c91a0106db56cb657e22d4e7c0";
    public static final String DESCRIPTION_SHA256 = "b1c1d7b1cf62847619b3017bb343083c599efda28988cec2c6bf6ee915f1a1cd";
    public static final int LINE_COUNT = 63;
    public static final List<CorePoint> CORE_POINTS = List.of(
            new CorePoint(1, CodeReviewCorePointKind.BUG, 23, 23, "트랜잭션이 없어 실패 시 재고와 쿠폰이 되돌아가지 않음"),
            new CorePoint(2, CodeReviewCorePointKind.BUG, 30, 34, "재고 검사와 차감 사이의 동시성 문제로 초과 판매"),
            new CorePoint(3, CodeReviewCorePointKind.BUG, 41, 45, "쿠폰 소유자와 사용 여부를 확인하지 않음"));

    private CodeReviewSeedProblem() {
    }

    private static String readResource(String path) {
        try (InputStream input = CodeReviewSeedProblem.class.getClassLoader().getResourceAsStream(path)) {
            if (input == null) {
                throw new IllegalArgumentException("테스트 리소스가 없습니다: " + path);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public record CorePoint(
            int pointNo,
            CodeReviewCorePointKind kind,
            Integer startLine,
            Integer endLine,
            String description
    ) {
    }
}
