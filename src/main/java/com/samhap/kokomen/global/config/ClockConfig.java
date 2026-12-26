package com.samhap.kokomen.global.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 서버가 지금 시각을 읽는 시계. Bedrock 실행기 작업이 큐에서 기다린 시간(제출부터 워커 시작까지)을 잰다. 테스트는 앞당길 수 있는 시계로
 * 서비스를 조립해 시간을 정한다. 벽시계라 NTP가 시각을 건너뛰면 그 구간의 대기 시간이 틀릴 수 있다.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
