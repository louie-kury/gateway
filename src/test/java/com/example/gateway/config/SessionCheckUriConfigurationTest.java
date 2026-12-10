package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SessionCheckUriConfigurationTest {

    @Test
    void 내부_서비스_이름의_HTTP와_HTTPS_주소를_허용한다() {
        for (String uri : new String[] {
                "http://auth-service:8080/internal/auth/sessions/check",
                "http://localhost:8080/internal/auth/sessions/check",
                "https://auth-service:8443/internal/auth/sessions/check",
                "https://auth.example.test/internal/auth/sessions/check"}) {
            assertThatCode(() -> configuration(uri).sessionChecker()).as(uri).doesNotThrowAnyException();
        }
    }

    @Test
    void 호스트_밖으로_나갈_수_있는_HTTP_주소를_거부한다() {
        for (String uri : new String[] {
                "http://auth.example.test/internal/auth/sessions/check",
                "http://10.0.1.5:8080/internal/auth/sessions/check",
                "http://[::1]:8080/internal/auth/sessions/check",
                "http://2130706433/internal/auth/sessions/check"}) {
            assertThatThrownBy(() -> configuration(uri)).as(uri).isInstanceOf(IllegalStateException.class);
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

    // 운영 배포 전 검사(.github/scripts/SessionCheckUriProbe.java)가 애플리케이션 검사와 같은 결과를 내는지 확인한다.
    @Test
    void 운영_배포_전_검사는_애플리케이션과_같은_주소만_허용한다() throws Exception {
        String[] candidates = {
                "http://auth-service:8080/internal/auth/sessions/check",
                "http://localhost:8080/internal/auth/sessions/check",
                "https://auth-service:8443/internal/auth/sessions/check",
                "https://auth.example.test/internal/auth/sessions/check",
                "http://auth.example.test/internal/auth/sessions/check",
                "http://10.0.1.5:8080/internal/auth/sessions/check",
                "http://[::1]:8080/internal/auth/sessions/check",
                "http://2130706433/internal/auth/sessions/check",
                "http:///internal/auth/sessions/check",
                "https://",
                "http://user:pass@auth-service/internal/auth/sessions/check",
                "http://auth-service/internal/auth/sessions/check#fragment",
                "http://auth_service/internal/auth/sessions/check",
                "http://auth service/check",
                "HTTP://auth-service/check",
                "ftp://auth-service/check",
                "auth-service/check",
                "",
        };
        for (String candidate : candidates) {
            assertThat(probeAllows(candidate)).as(candidate).isEqualTo(applicationAllows(candidate));
        }
        assertThat(probeAllows("http://auth-service:8080/internal/auth/sessions/check")).isTrue();
        assertThat(probeAllows("http://10.0.1.5:8080/internal/auth/sessions/check")).isFalse();
    }

    private static boolean applicationAllows(String sessionCheckUri) {
        try {
            configuration(sessionCheckUri).sessionChecker();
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
}
