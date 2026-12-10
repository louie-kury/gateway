package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SessionCheckUriConfigurationTest {

    @Test
    void 운영은_Auth_서비스_HTTP와_HTTPS_주소를_허용한다() {
        for (String uri : new String[] {
                "http://auth-service:8080/internal/auth/sessions/check",
                "https://auth-service:8443/internal/auth/sessions/check",
                "https://auth.example.test/internal/auth/sessions/check"}) {
            assertThatCode(() -> configuration(uri).sessionChecker(profiles("prod"))).as(uri)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void 운영은_Auth_서비스가_아닌_HTTP_주소를_거부한다() {
        for (String uri : new String[] {
                "http://localhost:8080/internal/auth/sessions/check",
                "http://member-service:8080/internal/auth/sessions/check",
                "http://auth-service:9090/internal/auth/sessions/check",
                "http://auth-service/internal/auth/sessions/check",
                "http://AUTH-SERVICE:8080/internal/auth/sessions/check",
                "http://auth.example.test/internal/auth/sessions/check",
                "http://10.0.1.5:8080/internal/auth/sessions/check"}) {
            assertThatThrownBy(() -> configuration(uri).sessionChecker(profiles("prod"))).as(uri)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void 프로필이_없거나_개발과_운영이_함께_있으면_운영_조건을_적용한다() {
        String uri = "http://localhost:8080/internal/auth/sessions/check";
        assertThatThrownBy(() -> configuration(uri).sessionChecker(profiles()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> configuration(uri).sessionChecker(profiles("dev", "prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 개발_프로필은_HTTP_주소를_제한하지_않는다() {
        for (String profile : new String[] {"local", "dev", "docker"}) {
            assertThatCode(() -> configuration("http://localhost:8081/internal/auth/sessions/check")
                    .sessionChecker(profiles(profile))).as(profile).doesNotThrowAnyException();
        }
    }

    @Test
    void 호스트가_없거나_userinfo_fragment가_있는_주소를_거부한다() {
        for (String uri : new String[] {
                "http:///internal/auth/sessions/check",
                "http://user:pass@auth-service:8080/internal/auth/sessions/check",
                "http://auth-service:8080/internal/auth/sessions/check#fragment",
                "http://auth_service/internal/auth/sessions/check",
                "ftp://auth-service/check",
                "auth-service/check"}) {
            assertThatThrownBy(() -> configuration(uri)).as(uri).isInstanceOf(IllegalStateException.class);
        }
    }

    // 운영 배포 전 검사(.github/scripts/SessionCheckUriProbe.java)가 애플리케이션 prod 검사와 같은 결과를 내는지 확인한다.
    @Test
    void 운영_배포_전_검사는_애플리케이션과_같은_주소만_허용한다() throws Exception {
        String[] candidates = {
                "http://auth-service:8080/internal/auth/sessions/check",
                "https://auth-service:8443/internal/auth/sessions/check",
                "https://auth.example.test/internal/auth/sessions/check",
                "http://localhost:8080/internal/auth/sessions/check",
                "http://member-service:8080/internal/auth/sessions/check",
                "http://auth-service:9090/internal/auth/sessions/check",
                "http://auth-service/internal/auth/sessions/check",
                "http://AUTH-SERVICE:8080/internal/auth/sessions/check",
                "http://auth.example.test/internal/auth/sessions/check",
                "http://10.0.1.5:8080/internal/auth/sessions/check",
                "http:///internal/auth/sessions/check",
                "https://",
                "http://user:pass@auth-service:8080/internal/auth/sessions/check",
                "http://auth-service:8080/internal/auth/sessions/check#fragment",
                "http://auth_service/internal/auth/sessions/check",
                "http://auth service/check",
                "HTTP://auth-service:8080/check",
                "ftp://auth-service/check",
                "auth-service/check",
                "",
        };
        for (String candidate : candidates) {
            assertThat(probeAllows(candidate)).as(candidate).isEqualTo(applicationAllows(candidate));
        }
        assertThat(probeAllows("http://auth-service:8080/internal/auth/sessions/check")).isTrue();
        assertThat(probeAllows("http://localhost:8080/internal/auth/sessions/check")).isFalse();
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

    private static MockEnvironment profiles(String... active) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles(active);
        return environment;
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
