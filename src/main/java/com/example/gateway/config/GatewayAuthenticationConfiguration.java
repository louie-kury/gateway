package com.example.gateway.config;

import com.example.gateway.adapter.out.jwt.JwksAccessTokenVerifier;
import com.example.gateway.adapter.out.jwt.JwksPublicKeyProvider;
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
        var uri = properties.getJwksUri();
        if (properties.getIssuer() == null || properties.getIssuer().isBlank()
                || properties.getAudience() == null || properties.getAudience().isBlank()
                || uri == null || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
            throw new IllegalStateException("gateway.auth issuer·audience·HTTP(S) JWKS 주소가 필요합니다.");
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
