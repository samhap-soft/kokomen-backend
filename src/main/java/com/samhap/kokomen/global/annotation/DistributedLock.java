package com.samhap.kokomen.global.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.TimeUnit;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface DistributedLock {

    /**
     * 락을 기다리는 기본 시간(초). 결과 저장 메서드의 토큰 락 대기도 이 값이라 Bedrock 실행기의 종료 대기 계산(AsyncConfig)이 참조한다.
     */
    long DEFAULT_WAIT_TIME_SECONDS = 3;

    String prefix();

    String key();

    long waitTime() default DEFAULT_WAIT_TIME_SECONDS;

    long leaseTime() default -1;

    TimeUnit timeUnit() default TimeUnit.SECONDS;
}
