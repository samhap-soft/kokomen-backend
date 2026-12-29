package com.samhap.kokomen.global.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.util.List;
import org.junit.jupiter.api.Test;

class IntegerListJsonConverterTest {

    private final IntegerListJsonConverter converter = new IntegerListJsonConverter();

    @Test
    void 정수_목록을_JSON_배열로_쓰고_읽는다() {
        assertAll(
                () -> assertThat(converter.convertToDatabaseColumn(List.of(1, 3))).isEqualTo("[1,3]"),
                () -> assertThat(converter.convertToDatabaseColumn(List.of())).isEqualTo("[]"),
                () -> assertThat(converter.convertToEntityAttribute("[1, 3]")).containsExactly(1, 3),
                () -> assertThat(converter.convertToEntityAttribute("[]")).isEmpty()
        );
    }

    // StringListJsonConverter와 같이 null은 그대로 NULL로 쓰고, NULL과 빈 값은 빈 목록으로 읽는다.
    @Test
    void null은_NULL로_쓰고_NULL은_빈_목록으로_읽는다() {
        assertAll(
                () -> assertThat(converter.convertToDatabaseColumn(null)).isNull(),
                () -> assertThat(converter.convertToEntityAttribute(null)).isEmpty(),
                () -> assertThat(converter.convertToEntityAttribute(" ")).isEmpty()
        );
    }
}
