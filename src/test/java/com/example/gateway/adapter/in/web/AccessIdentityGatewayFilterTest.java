package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.adapter.out.jwt.HmacAccessTokenVerifier;
import com.example.gateway.adapter.out.jwt.HmacInternalTokenIssuer;
import com.example.gateway.application.domain.service.AuthenticateRequestService;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class AccessIdentityGatewayFilterTest {

    private static final String ACCESS_SECRET =
            "test-jwt-secret-key-must-be-at-least-256-bits-long-for-hs256-algorithm";
    private static final String INTERNAL_SECRET = "test-internal-auth-secret-not-for-production-use-256bit";

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "POST, /auth-service/api/auth/login",
            "POST, /auth-service/api/auth/sign-up",
            "GET, /board-service/api/boards",
            "GET, /board-service/api/posts?boardUuid=sample",
            "GET, /board-service/api/posts/1a108240-90c0-43ad-a35f-914873ccfbf1",
            "GET, /actuator/health",
            "GET, /swagger-services-config"
    })
    void allowsPublicRequestWithoutAccessToken(String method, String path) {
        var request = MockServerHttpRequest.method(HttpMethod.valueOf(method), path).build();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(request)).isFalse();
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "GET, /auth-service/api/auth/login",
            "POST, /auth-service/api/auth/signup/caregiver",
            "POST, /auth-service/api/auth/signup/email/code",
            "POST, /member-service/api/auth/login",
            "GET, /member-service/api/members/me",
            "GET, /member-service/api/posts",
            "GET, /board-service/api/boards/42",
            "POST, /board-service/api/boards",
            "PATCH, /board-service/api/boards/42",
            "DELETE, /board-service/api/boards/42",
            "POST, /board-service/api/posts",
            "PATCH, /board-service/api/posts/42",
            "DELETE, /board-service/api/posts/42",
            "GET, /board-service/api/posts/42/comments",
            "POST, /board-service/api/docs",
            "GET, /board-service/api/docs/private",
            "GET, /service-docs/board-service/v3/api-docs"
    })
    void requiresAccessTokenForProtectedRequest(String method, String path) {
        var request = MockServerHttpRequest.method(HttpMethod.valueOf(method), path).build();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(request)).isTrue();
    }

    @Test
    void publicPathDropsClientIdentityHeaders() {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(false));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/auth-service/api/auth/login")
                        .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged-account")
                        .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged-token")
                        .build());

        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        HttpHeaders headers = forwarded.get().getRequest().getHeaders();
        assertThat(headers.getFirst(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER)).isNull();
        assertThat(headers.getFirst(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER)).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void missingTokenOnProtectedPathIsUnauthorized() {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(false));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/auth-service/api/auth/me").build());

        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void validTokenReplacesClientIdentityWithInternalToken() {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(false));
        String accountId = "account-uuid";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/auth-service/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(accountId, "user"))
                        .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged-account")
                        .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged-token")
                        .build());

        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        HttpHeaders headers = forwarded.get().getRequest().getHeaders();
        assertThat(headers.getFirst(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER)).isEqualTo(accountId);
        String internalToken = headers.getFirst(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER);
        assertThat(internalToken).isNotEqualTo("forged-token");
        Claims claims = Jwts.parser().verifyWith(key(INTERNAL_SECRET)).build()
                .parseSignedClaims(internalToken).getPayload();
        assertThat(claims.getSubject()).isEqualTo(accountId);
        assertThat(claims.get("accountId", String.class)).isEqualTo(accountId);
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getIssuedAt()).isNotNull();
        assertThat(claims.getExpiration()).isAfter(new Date());
        assertThat(claims.getExpiration()).isBefore(new Date(System.currentTimeMillis() + 70_000));
    }

    @Test
    void revokedTokenIsUnauthorized() {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(true));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/auth-service/api/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid", "user"))
                        .build());

        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void revocationLookupFailureKeepsTheExistingUnauthorizedResponse() {
        var filter = filter(tokenId -> Mono.error(new IllegalStateException("unavailable")));
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid", "user")));

        filter.filter(exchange, next -> {
            throw new AssertionError("A failed lookup must not forward the request");
        }).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void downstreamFailureKeepsTheExistingUnauthorizedResponse() {
        var filter = filter(tokenId -> Mono.just(false));
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid", "user")));

        filter.filter(exchange, next -> Mono.error(new IllegalStateException("downstream"))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private AccessIdentityGatewayFilter filter(RevokedAccessTokenLookup lookup) {
        var service = new AuthenticateRequestService(
                new HmacAccessTokenVerifier(key(ACCESS_SECRET)), lookup,
                new HmacInternalTokenIssuer(key(INTERNAL_SECRET), Duration.ofSeconds(60), Clock.systemUTC()));
        return new AccessIdentityGatewayFilter(service);
    }

    private static SecretKey key(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private static String accessToken(String accountId, String loginId) {
        SecretKey key = Keys.hmacShaKeyFor(ACCESS_SECRET.getBytes(StandardCharsets.UTF_8));
        Date now = new Date();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(accountId)
                .claim("loginId", loginId)
                .claim("type", "access")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 3_600_000))
                .signWith(key)
                .compact();
    }
}
