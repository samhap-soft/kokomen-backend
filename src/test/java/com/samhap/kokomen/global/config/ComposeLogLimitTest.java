package com.samhap.kokomen.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * dockerd에 기본 로그 상한이 없어(daemon.json 없음) compose가 지정하지 않은 컨테이너의 stdout 로그는 끝없이 큰다.
 * 2026-12-14 같은 호스트의 컨테이너 로그가 5.4G까지 커져 루트 디스크를 채웠고, Valkey가 쓰기를 거부하고(MISCONF)
 * API가 헬스체크 실패로 라우팅에서 빠졌다. 새로 추가한 서비스가 상한 없이 배포되지 않도록 모든 서비스를 확인한다.
 */
class ComposeLogLimitTest {

    private static final String SERVICES_PREFIX = "services.";

    static Stream<Path> composeFiles() {
        return Stream.of(
                Path.of("docker", "prod", "api", "docker-compose-prod.yml"),
                Path.of("docker", "dev", "docker-compose-dev.yml")
        );
    }

    @ParameterizedTest
    @MethodSource("composeFiles")
    void 모든_서비스는_json_file_로그의_크기와_개수에_상한을_둔다(Path compose) throws IOException {
        Map<String, Object> properties = flatten(compose);
        Set<String> services = serviceNames(properties);

        assertThat(services).as("%s의 서비스", compose).isNotEmpty();
        for (String service : services) {
            String logging = SERVICES_PREFIX + service + ".logging.";
            assertThat(properties.get(logging + "driver")).as("%s %s의 로그 드라이버", compose, service)
                    .isEqualTo("json-file");
            assertThat(properties.get(logging + "options.max-size")).as("%s %s의 max-size", compose, service)
                    .isNotNull();
            assertThat(properties.get(logging + "options.max-file")).as("%s %s의 max-file", compose, service)
                    .isNotNull();
        }
    }

    private static Map<String, Object> flatten(Path yaml) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(yaml.toString(),
                new FileSystemResource(yaml));
        assertThat(sources).as("%s의 YAML 문서", yaml).hasSize(1);
        EnumerablePropertySource<?> source = (EnumerablePropertySource<?>) sources.getFirst();
        return Stream.of(source.getPropertyNames())
                .collect(Collectors.toMap(name -> name, source::getProperty));
    }

    private static Set<String> serviceNames(Map<String, Object> properties) {
        Set<String> services = new TreeSet<>();
        for (String name : properties.keySet()) {
            if (name.startsWith(SERVICES_PREFIX)) {
                String rest = name.substring(SERVICES_PREFIX.length());
                services.add(rest.substring(0, rest.indexOf('.')));
            }
        }
        return services;
    }
}
