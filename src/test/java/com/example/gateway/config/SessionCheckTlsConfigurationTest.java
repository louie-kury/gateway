package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SessionCheckTlsConfigurationTest {

    @Test
    void 운영_프로필은_HTTP_세션_확인_주소를_거부한다() {
        assertThatThrownBy(() -> configuration("http://auth-service:8080/internal/auth/sessions/check")
                .sessionChecker(profiles("prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 프로필이_없으면_HTTP를_거부한다() {
        assertThatThrownBy(() -> configuration("http://auth-service:8080/internal/auth/sessions/check")
                .sessionChecker(profiles()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 개발과_운영_프로필이_함께_있으면_HTTP를_거부한다() {
        assertThatThrownBy(() -> configuration("http://auth-service:8080/internal/auth/sessions/check")
                .sessionChecker(profiles("dev", "prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 운영_프로필은_HTTPS를_허용한다() {
        assertThatCode(() -> configuration("https://auth-service:8443/internal/auth/sessions/check")
                .sessionChecker(profiles("prod")))
                .doesNotThrowAnyException();
    }

    @Test
    void 개발_프로필은_HTTP를_허용한다() {
        for (String profile : new String[] {"local", "dev", "docker"}) {
            assertThatCode(() -> configuration("http://auth-service:8080/internal/auth/sessions/check")
                    .sessionChecker(profiles(profile)))
                    .doesNotThrowAnyException();
        }
    }

    // 운영 배포 전 검사(.github/scripts/SessionCheckUriProbe.java)가 애플리케이션 prod 검사와 같은 결과를 내는지 확인한다.
    @Test
    void 운영_배포_전_검사는_애플리케이션과_같은_주소만_허용한다() throws Exception {
        String[] candidates = {
                "https://auth-service:8443/internal/auth/sessions/check",
                "https://auth.example.test/internal/auth/sessions/check",
                "https:///internal/auth/sessions/check",
                "https://",
                "https://user:pass@auth-service/internal/auth/sessions/check",
                "https://auth-service/internal/auth/sessions/check#fragment",
                "https://auth_service/internal/auth/sessions/check",
                "https://auth service/check",
                "http://auth-service:8080/internal/auth/sessions/check",
                "HTTPS://auth-service/check",
                "auth-service/check",
                "",
        };
        for (String candidate : candidates) {
            assertThat(probeAllows(candidate)).as(candidate).isEqualTo(applicationAllows(candidate));
        }
        assertThat(probeAllows("https://auth-service:8443/internal/auth/sessions/check")).isTrue();
        assertThat(probeAllows("https:///internal/auth/sessions/check")).isFalse();
    }

    private static boolean applicationAllows(String sessionCheckUri) {
        try {
            configuration(sessionCheckUri).sessionChecker(profiles("prod"));
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static boolean probeAllows(String sessionCheckUri) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, ".github/scripts/SessionCheckUriProbe.java", sessionCheckUri)
                .redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        return process.waitFor() == 0;
    }

    private static GatewayAuthenticationConfiguration configuration(String sessionCheckUri) {
        var properties = new GatewayAuthProperties();
        properties.setIssuer("https://auth.example.test");
        properties.setAudience("gateway-test");
        properties.setJwksUri(URI.create("http://auth-service:8080/.well-known/jwks.json"));
        properties.setSessionCheckUri(URI.create(sessionCheckUri));
        properties.setSessionCheckKey("test-session-check-key");
        properties.setInternalTokenSecret("test-internal-token-secret-32-bytes-min");
        return new GatewayAuthenticationConfiguration(properties);
    }

    private static MockEnvironment profiles(String... active) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles(active);
        return environment;
    }
}
