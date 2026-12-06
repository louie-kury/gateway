package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.adapter.out.jwt.HmacInternalTokenIssuer;
import com.example.gateway.application.domain.service.AuthenticateRequestService;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class AccessIdentityGatewayFilterTest {

    private static final AuthenticateAuthServiceUseCase UNEXPECTED_SERVICE_AUTHENTICATION = (key, scope) -> {
        throw new AssertionError("must not authenticate service");
    };
    private static final String INTERNAL_SECRET = "test-internal-auth-secret-not-for-production-use-256bit";

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "POST, /auth-service/api/auth/login",
            "POST, /auth-service/api/auth/sign-up",
            "POST, /auth-service/api/auth/signup/caregiver",
            "POST, /auth-service/api/auth/signup/login-id/check",
            "POST, /auth-service/api/auth/signup/nickname/check",
            "POST, /auth-service/api/auth/signup/email/code",
            "POST, /auth-service/api/auth/signup/email/verify",
            "POST, /auth-service/api/auth/signup/email/proof/revoke",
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
            "GET, /auth-service/api/auth/signup/caregiver",
            "GET, /auth-service/api/auth/signup/login-id/check",
            "GET, /auth-service/api/auth/signup/nickname/check",
            "GET, /auth-service/api/auth/signup/email/code",
            "GET, /auth-service/api/auth/signup/email/verify",
            "GET, /auth-service/api/auth/signup/email/proof/revoke",
            "POST, /auth-service/api/auth/signup/nickname/check/",
            "POST, /auth-service/api/auth/signup/nickname/check/private",
            "POST, /auth-service/api/auth/signup/unknown",
            "POST, /auth-service/api/auth/refresh",
            "POST, /auth-service/api/auth/logout",
            "POST, /member-service/api/auth/signup/nickname/check",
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

    @ParameterizedTest
    @ValueSource(strings = {
            "/auth-service/api/auth/login",
            "/auth-service/api/auth/sign-up",
            "/auth-service/api/auth/signup/caregiver",
            "/auth-service/api/auth/signup/login-id/check",
            "/auth-service/api/auth/signup/nickname/check",
            "/auth-service/api/auth/signup/email/code",
            "/auth-service/api/auth/signup/email/verify",
            "/auth-service/api/auth/signup/email/proof/revoke"
    })
    void publicPathDropsClientIdentityHeaders(String path) {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(false));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(path)
                        .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged-account")
                        .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged-token")
                        .build());

        routeTo(exchange, "lb://media-service");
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

        routeTo(exchange, "lb://media-service");
        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .isEqualTo("{\"code\":\"LOGIN_REQUIRED\",\"message\":\"로그인이 필요합니다.\"}");
    }

    @Test
    void validTokenReplacesClientIdentityWithInternalToken() {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        AccessIdentityGatewayFilter filter = filter(tokenId -> Mono.just(false));
        String accountId = "account-uuid";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/auth-service/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(accountId))
                        .header(HttpHeaders.HOST, "board-service")
                        .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged-account")
                        .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged-token")
                        .build());

        routeTo(exchange, "lb://media-service");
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
        assertThat(claims.getIssuer()).isEqualTo("gateway");
        assertThat(claims.getAudience()).containsExactly("media-service");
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
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid"))
                        .build());

        routeTo(exchange, "lb://media-service");
        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .isEqualTo("{\"code\":\"ACCESS_TOKEN_REVOKED\",\"message\":\"종료된 로그인입니다. 다시 로그인해 주세요.\"}");
    }

    @Test
    void revocationLookupFailurePropagates() {
        var filter = filter(tokenId -> Mono.error(new IllegalStateException("unavailable")));
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid")));

        routeTo(exchange, "lb://media-service");
        reactor.test.StepVerifier.create(filter.filter(exchange, next -> {
            throw new AssertionError("A failed lookup must not forward the request");
        })).expectError(IllegalStateException.class).verify();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void downstreamFailurePropagates() {
        var filter = filter(tokenId -> Mono.just(false));
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken("account-uuid")));

        routeTo(exchange, "lb://media-service");
        reactor.test.StepVerifier.create(filter.filter(exchange,
                next -> Mono.error(new InvalidAccessTokenException())))
                .expectError(InvalidAccessTokenException.class).verify();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    private AccessIdentityGatewayFilter filter(RevokedAccessTokenLookup lookup) {
        var service = new AuthenticateRequestService(
                token -> Mono.just(new AccessIdentity(token, "jti")), lookup,
                new HmacInternalTokenIssuer(key(INTERNAL_SECRET), Duration.ofSeconds(60), Clock.systemUTC()));
        return new AccessIdentityGatewayFilter(service, UNEXPECTED_SERVICE_AUTHENTICATION);
    }

    private static SecretKey key(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private static String accessToken(String accountId) {
        return accountId;
    }

    @Test
    void keyLookupFailureReturns503WithoutForwarding() {
        var filter = new AccessIdentityGatewayFilter((token, targetService) ->
                Mono.error(new AccessTokenVerificationUnavailableException()), UNEXPECTED_SERVICE_AUTHENTICATION);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer input"));
        routeTo(exchange, "lb://media-service");
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo(
                "{\"code\":\"AUTH_SERVICE_UNAVAILABLE\","
                        + "\"message\":\"로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.\"}");
    }

    @Test
    void invalidTokenReturns401WithoutForwarding() {
        var filter = new AccessIdentityGatewayFilter((token, targetService) ->
                Mono.error(new InvalidAccessTokenException()), UNEXPECTED_SERVICE_AUTHENTICATION);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer input"));
        routeTo(exchange, "lb://media-service");
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @CsvSource({"INVALID, ACCESS_TOKEN_INVALID, 로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요.",
            "EXPIRED, ACCESS_TOKEN_EXPIRED, 로그인이 만료되었습니다. 다시 로그인해 주세요.",
            "REVOKED, ACCESS_TOKEN_REVOKED, 종료된 로그인입니다. 다시 로그인해 주세요."})
    void explainsTheAuthenticationFailureWithoutForwarding(InvalidAccessTokenException.Reason reason,
            String code, String message) {
        var filter = new AccessIdentityGatewayFilter((token, targetService) ->
                Mono.error(new InvalidAccessTokenException(reason)), UNEXPECTED_SERVICE_AUTHENTICATION);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer input"));
        routeTo(exchange, "lb://member-service");
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .isEqualTo("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    @Test
    void rejectsDuplicateAuthorizationHeadersBeforeAuthentication() {
        var filter = new AccessIdentityGatewayFilter((token, targetService) ->
                Mono.error(new AssertionError("must not authenticate")), UNEXPECTED_SERVICE_AUTHENTICATION);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer first", "Bearer second"));
        routeTo(exchange, "lb://media-service");
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"code\":\"ACCESS_TOKEN_INVALID\"");
    }
    @ParameterizedTest
    @ValueSource(strings = {"", "http://media-service", "lb:/missing"})
    void cannotIssueAnInternalTokenWithoutATrustedServiceRoute(String targetUri) {
        var filter = new AccessIdentityGatewayFilter((token, targetService) ->
                Mono.error(new AssertionError("must not authenticate without a trusted target")),
                UNEXPECTED_SERVICE_AUTHENTICATION);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer input"));
        if (!targetUri.isEmpty()) {
            routeTo(exchange, targetUri);
        }
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static void routeTo(MockServerWebExchange exchange, String targetUri) {
        var route = mock(Route.class);
        when(route.getUri()).thenReturn(URI.create(targetUri));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);
    }

}
