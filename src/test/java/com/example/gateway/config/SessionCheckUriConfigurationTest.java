package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.Test;

class SessionCheckUriConfigurationTest {

    @Test
    void 내부_네트워크_HTTP와_HTTPS_주소를_허용한다() {
        for (String uri : new String[] {
                "http://auth-service:8080/internal/auth/sessions/check",
                "https://auth-service:8443/internal/auth/sessions/check"}) {
            assertThatCode(() -> configuration(uri).sessionChecker()).as(uri).doesNotThrowAnyException();
        }
    }

    @Test
    void 호스트가_없거나_userinfo_fragment가_있는_주소를_거부한다() {
        for (String uri : new String[] {
                "http:///internal/auth/sessions/check",
                "http://user:pass@auth-service/internal/auth/sessions/check",
                "http://auth-service/internal/auth/sessions/check#fragment",
                "http://auth_service/internal/auth/sessions/check",
                "ftp://auth-service/check",
                "auth-service/check"}) {
            assertThatThrownBy(() -> configuration(uri)).as(uri).isInstanceOf(IllegalStateException.class);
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
}
