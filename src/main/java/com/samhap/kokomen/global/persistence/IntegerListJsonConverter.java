package com.samhap.kokomen.global.persistence;

import com.samhap.kokomen.global.infrastructure.Jackson2CompatibleJsonMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 정수 목록을 JSON 배열 컬럼에 저장한다. {@link StringListJsonConverter}와 같이 null은 NULL로 쓰고, NULL과 빈 값은 빈 목록으로 읽는다.
 */
@Converter
public class IntegerListJsonConverter implements AttributeConverter<List<Integer>, String> {

    private static final ObjectMapper MAPPER = Jackson2CompatibleJsonMapper.builder().build();
    private static final TypeReference<List<Integer>> TYPE = new TypeReference<>() {
    };

    @Override
    public String convertToDatabaseColumn(List<Integer> attribute) {
        if (attribute == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(attribute);
        } catch (JacksonException e) {
            throw new IllegalStateException("List<Integer> 직렬화 실패", e);
        }
    }

    @Override
    public List<Integer> convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(dbData, TYPE);
        } catch (JacksonException e) {
            throw new IllegalStateException("List<Integer> 역직렬화 실패", e);
        }
    }
}
