package com.example.gateway.config;

import com.example.gateway.adapter.out.http.AuthSessionCheckClient;
import com.example.gateway.adapter.out.jwt.JwksAccessTokenVerifier;
import com.example.gateway.adapter.out.jwt.JwksPublicKeyProvider;
import com.example.gateway.adapter.out.jwt.HmacInternalTokenIssuer;
import com.example.gateway.application.domain.service.AuthenticateRequestService;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import com.example.gateway.application.port.out.CheckSessionPort;
import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import io.jsonwebtoken.security.Keys;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import javax.crypto.SecretKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import io.netty.channel.ChannelOption;
import reactor.netty.http.client.HttpClient;

@Configuration(proxyBeanMethods = false)
public class GatewayAuthenticationConfiguration {

    private final GatewayAuthProperties properties;
    private final SecretKey internalKey;
    private final Duration internalTtl;

    public GatewayAuthenticationConfiguration(GatewayAuthProperties properties) {
        this.properties = properties;
        this.internalKey = hmac(properties.getInternalTokenSecret(), "gateway.auth.internal-token-secret");
        if (properties.getIssuer() == null || properties.getIssuer().isBlank()
                || properties.getAudience() == null || properties.getAudience().isBlank()
                || !isHttpUri(properties.getJwksUri()) || !isHttpUri(properties.getSessionCheckUri())) {
            throw new IllegalStateException("gateway.auth issuer·audience·HTTP(S) JWKS·세션 확인 주소가 필요합니다.");
        }
        Duration ttl = properties.getInternalTokenTtl() == null
                ? Duration.ofSeconds(60) : properties.getInternalTokenTtl();
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException("gateway.auth.internal-token-ttl 은 5분 이하이어야 합니다.");
        }
        this.internalTtl = ttl;
    }

    @Bean
    VerifyAccessTokenPort accessTokenVerifier() {
        var http = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 1000)
                .responseTimeout(Duration.ofSeconds(2)).followRedirect(false).disableRetry(true);
        var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(http)).build();
        var clock = Clock.systemUTC();
        return new JwksAccessTokenVerifier(
                new JwksPublicKeyProvider(client, properties.getJwksUri(), clock),
                properties.getIssuer(), properties.getAudience(), clock);
    }

    @Bean
    HmacInternalTokenIssuer internalTokenIssuer() {
        return new HmacInternalTokenIssuer(internalKey, internalTtl, Clock.systemUTC());
    }

    @Bean
    CheckSessionPort sessionChecker(Environment environment) {
        // 운영은 같은 호스트 내부 Docker 네트워크 + 전용 비밀값으로 보호한다(#53). 개발 프로필(local·dev·docker)은 HTTP 주소를 제한하지 않는다.
        boolean development = environment.acceptsProfiles(Profiles.of("local", "dev", "docker"))
                && !environment.acceptsProfiles(Profiles.of("prod", "production"));
        if (!development && !isProductionSessionCheckUri(properties.getSessionCheckUri())) {
            throw new IllegalStateException("운영 gateway.auth.session-check-uri 는 HTTPS 또는 http://auth-service:8080 이어야 합니다(#53).");
        }
        // Auth 계약: 연결 200ms, 전체 500ms(어댑터), 자동 재시도 없음, 연결 재사용(기본 풀).
        var http = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 200)
                .followRedirect(false).disableRetry(true);
        var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(http)).build();
        return new AuthSessionCheckClient(client, properties.getSessionCheckUri(), properties.getSessionCheckKey());
    }

    @Bean
    AuthenticateRequestUseCase authenticateRequestUseCase(VerifyAccessTokenPort verifier,
            RevokedAccessTokenLookup revokedTokens, CheckSessionPort sessions, IssueInternalTokenPort issuer) {
        return new AuthenticateRequestService(verifier, revokedTokens, sessions, issuer);
    }

    private static boolean isHttpUri(URI uri) {
        return uri != null && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()));
    }

    // 운영 평문 HTTP는 Compose의 Auth 서비스(auth-service:8080)만 허용한다. 세션 확인 키가 다른 호스트로 나가거나
    // localhost(Gateway 자신)로 잘못 설정되는 것을 막는다. .github/scripts/SessionCheckUriProbe.java가 같은 조건을 쓴다.
    private static boolean isProductionSessionCheckUri(URI uri) {
        return "https".equals(uri.getScheme()) || "auth-service".equals(uri.getHost()) && uri.getPort() == 8080;
    }

    private static SecretKey hmac(String secret, String name) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(name + " 는 HS256용으로 32바이트 이상이어야 합니다.");
        }
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
