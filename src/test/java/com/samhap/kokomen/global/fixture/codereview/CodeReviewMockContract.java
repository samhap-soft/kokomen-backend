package com.samhap.kokomen.global.fixture.codereview;

import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeType;
import tools.jackson.databind.node.ObjectNode;

/**
 * 목 계약 원본(codereview/mock-contract/*.json, dev.kokomen.kr 목 핸들러의 응답)과 백엔드 응답을 비교한다. 비교하는 것은 객체마다의 키
 * 집합(목에 없는 키나 목에만 있는 키가 있으면 어긋남), 값이 null인 자리, 값의 JSON 타입(문자열·수·불·배열·객체), 배열 길이, 그리고
 * exactPaths에 적은 자리의 값이다. 경로는 {@code review.comments[].comment_id}처럼 배열 첨자를 뺀 이름이다.
 */
public final class CodeReviewMockContract {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();

    private CodeReviewMockContract() {
    }

    public static JsonNode read(String name) {
        String path = "codereview/mock-contract/" + name + ".json";
        try (InputStream input = CodeReviewMockContract.class.getClassLoader().getResourceAsStream(path)) {
            if (input == null) {
                throw new IllegalArgumentException("테스트 리소스가 없습니다: " + path);
            }
            return MAPPER.readTree(input);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 목 원본에서 키를 뺀다. 백엔드가 일부러 넣지 않기로 한 필드(리포트의 순위)를 비교에서 빼는 데 쓴다.
     */
    public static JsonNode without(JsonNode mock, String... fieldNames) {
        ObjectNode copy = (ObjectNode) mock.deepCopy();
        copy.remove(List.of(fieldNames));
        return copy;
    }

    /**
     * @return 어긋난 곳의 설명. 같으면 빈 목록이다
     */
    public static List<String> differences(JsonNode mock, JsonNode actual, Set<String> exactPaths) {
        List<String> differences = new ArrayList<>();
        compare("", "", mock, actual, exactPaths, differences);
        return differences;
    }

    private static void compare(String path, String pattern, JsonNode mock, JsonNode actual, Set<String> exactPaths,
                                List<String> differences) {
        JsonNodeType mockType = mock.getNodeType();
        JsonNodeType actualType = actual.getNodeType();
        if (mockType != actualType) {
            differences.add(path + ": 타입이 다르다 (목 " + mockType + ", 백엔드 " + actualType + ")");
            return;
        }
        if (exactPaths.contains(pattern) && !mock.equals(actual)) {
            differences.add(path + ": 값이 다르다 (목 " + mock + ", 백엔드 " + actual + ")");
        }
        if (mock.isObject()) {
            Set<String> mockKeys = new TreeSet<>(mock.propertyNames());
            Set<String> actualKeys = new TreeSet<>(actual.propertyNames());
            if (!mockKeys.equals(actualKeys)) {
                differences.add(path + ": 키가 다르다 (목 " + mockKeys + ", 백엔드 " + actualKeys + ")");
            }
            for (String key : mockKeys) {
                if (actualKeys.contains(key)) {
                    String childPath = path.isEmpty() ? key : path + "." + key;
                    String childPattern = pattern.isEmpty() ? key : pattern + "." + key;
                    compare(childPath, childPattern, mock.get(key), actual.get(key), exactPaths, differences);
                }
            }
            return;
        }
        if (mock.isArray()) {
            if (mock.size() != actual.size()) {
                differences.add(path + ": 배열 길이가 다르다 (목 " + mock.size() + ", 백엔드 " + actual.size() + ")");
                return;
            }
            for (int index = 0; index < mock.size(); index++) {
                compare(path + "[" + index + "]", pattern + "[]", mock.get(index), actual.get(index), exactPaths,
                        differences);
            }
        }
    }
}
