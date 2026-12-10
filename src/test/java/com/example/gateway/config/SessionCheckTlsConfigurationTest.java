package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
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
