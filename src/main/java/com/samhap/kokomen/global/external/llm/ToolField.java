package com.samhap.kokomen.global.external.llm;

import java.util.List;

/**
 * provider 중립적인 tool/function 스키마의 필드 서술자. 필드는 string(enumValues가 있으면 그 값 중 하나), 정수, 원소가 정수인 배열,
 * 원소가 객체인 배열 중 하나다({@link ToolFieldType}). 객체 배열이면 itemFields가 원소 객체의 속성이고 원소 안의 required도
 * itemFields의 required를 따른다. 여기서는 이름/설명/enum/required 여부와 배열 원소의 속성만 표현하고, provider 형식은 렌더러가 정한다.
 */
public record ToolField(String name, String description, List<String> enumValues, boolean required,
                        List<ToolField> itemFields, ToolFieldType type) {

    public static ToolField required(String name, String description) {
        return new ToolField(name, description, null, true, null, ToolFieldType.STRING);
    }

    public static ToolField requiredEnum(String name, String description, List<String> enumValues) {
        return new ToolField(name, description, enumValues, true, null, ToolFieldType.STRING);
    }

    public static ToolField requiredObjectArray(String name, String description, List<ToolField> itemFields) {
        return new ToolField(name, description, null, true, List.copyOf(itemFields), ToolFieldType.OBJECT_ARRAY);
    }

    public static ToolField requiredInteger(String name, String description) {
        return new ToolField(name, description, null, true, null, ToolFieldType.INTEGER);
    }

    public static ToolField requiredIntegerArray(String name, String description) {
        return new ToolField(name, description, null, true, null, ToolFieldType.INTEGER_ARRAY);
    }

    public boolean isObjectArray() {
        return type == ToolFieldType.OBJECT_ARRAY;
    }
}
