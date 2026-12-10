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
        if (!isInternalOrHttps(properties.getSessionCheckUri())) {
            throw new IllegalStateException("HTTP 세션 확인 주소는 내부 서비스 이름(예: auth-service)만 허용합니다(#53).");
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
    CheckSessionPort sessionChecker() {
        // 같은 호스트 내부 Docker 네트워크 + 전용 비밀값으로 보호한다. 주소 조건은 생성자의 isInternalOrHttps(#53).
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

    // 세션 확인 키는 평문 HTTP로 호스트 밖에 나가면 안 된다. HTTP는 점 없는 Docker 서비스 이름만 허용하고 IP·FQDN은 거부한다.
    // .github/scripts/SessionCheckUriProbe.java가 같은 조건을 쓴다.
    private static boolean isInternalOrHttps(URI uri) {
        return "https".equals(uri.getScheme()) || uri.getHost().matches("(?i)[a-z][a-z0-9-]*");
    }

    private static SecretKey hmac(String secret, String name) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(name + " 는 HS256용으로 32바이트 이상이어야 합니다.");
        }
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
