package com.samhap.kokomen.global.external.llm;

/**
 * 도구 필드의 값 모양. 렌더러가 provider 형식의 타입으로 바꾼다.
 */
public enum ToolFieldType {

    // 문자열. enumValues가 있으면 그 값 중 하나다.
    STRING,
    INTEGER,
    // 원소가 정수인 배열
    INTEGER_ARRAY,
    // 원소가 객체인 배열. 원소의 속성은 itemFields다.
    OBJECT_ARRAY,
    ;
}
