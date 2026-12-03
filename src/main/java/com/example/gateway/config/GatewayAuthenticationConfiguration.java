package com.example.gateway.config;

import com.example.gateway.adapter.out.jwt.HmacAccessTokenVerifier;
import com.example.gateway.adapter.out.jwt.HmacInternalTokenIssuer;
import com.example.gateway.application.domain.service.AuthenticateRequestService;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import javax.crypto.SecretKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class GatewayAuthenticationConfiguration {

    private final SecretKey accessKey;
    private final SecretKey internalKey;
    private final Duration internalTtl;

    public GatewayAuthenticationConfiguration(GatewayAuthProperties properties) {
        this.accessKey = hmac(properties.getAccessTokenSecret(), "gateway.auth.access-token-secret");
        this.internalKey = hmac(properties.getInternalTokenSecret(), "gateway.auth.internal-token-secret");
        if (properties.getAccessTokenSecret().equals(properties.getInternalTokenSecret())) {
            throw new IllegalStateException("액세스 토큰 비밀과 내부 토큰 비밀은 달라야 합니다.");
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
        return new HmacAccessTokenVerifier(accessKey);
    }

    @Bean
    IssueInternalTokenPort internalTokenIssuer() {
        return new HmacInternalTokenIssuer(internalKey, internalTtl, Clock.systemUTC());
    }

    @Bean
    AuthenticateRequestUseCase authenticateRequestUseCase(
            VerifyAccessTokenPort verifier, RevokedAccessTokenLookup revokedTokens, IssueInternalTokenPort issuer) {
        return new AuthenticateRequestService(verifier, revokedTokens, issuer);
    }

    private static SecretKey hmac(String secret, String name) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(name + " 는 HS256용으로 32바이트 이상이어야 합니다.");
        }
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
