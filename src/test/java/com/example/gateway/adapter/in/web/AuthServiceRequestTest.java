package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.adapter.out.jwt.HmacInternalTokenIssuer;
import com.example.gateway.application.domain.service.AuthenticateAuthService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class AuthServiceRequestTest {

    private static final String KEY = "test-only-auth-service-key-over-thirty-two-bytes";
    private static final String SECRET = "test-only-internal-signing-key-over-thirty-two-bytes";
    private static final String PROFILE = "/member-service/api/internal/profiles/550e8400-e29b-41d4-a716-446655440000";
    private static final String NICKNAME = "/member-service/api/internal/nicknames/availability";

    @ParameterizedTest
    @CsvSource({"POST, profiles:create", "GET, nicknames:read"})
    void authenticatesOnlyTheRequiredScopeAndDropsCredentials(String method, String scope) {
        var path = method.equals("POST") ? PROFILE : NICKNAME + "?nickname=Hello";
        var exchange = exchange(method, path, KEY);
        var forwarded = new AtomicReference<ServerWebExchange>();
        filter(KEY).filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();
        var request = forwarded.get().getRequest();
        assertThat(request.getURI()).isEqualTo(exchange.getRequest().getURI());
        assertThat(request.getMethod()).isEqualTo(exchange.getRequest().getMethod());
        assertThat(request.getHeaders().getFirst("X-Auth-Service-Key")).isNull();
        assertThat(request.getHeaders().getFirst("X-Account-Id")).isNull();
        assertThat(request.getHeaders().getFirst("Authorization")).isNull();
        assertThat(request.getHeaders().get("X-Internal-Token")).hasSize(1);
        var claims = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .build().parseSignedClaims(request.getHeaders().getFirst("X-Internal-Token")).getPayload();
        assertThat(claims.getIssuer()).isEqualTo("gateway");
        assertThat(claims.getSubject()).isEqualTo("auth-service");
        assertThat(claims.getAudience()).containsExactly("member-service");
        assertThat(claims.get("scope")).isEqualTo(scope);
        assertThat(claims).doesNotContainKey("accountId");
        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofSeconds(60));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong", "duplicate", "combined"})
    void rejectsInvalidCredentialsEvenWithAUserToken(String problem) {
        String[] keys = switch (problem) {
            case "missing" -> new String[0];
            case "wrong" -> new String[]{"wrong"};
            case "duplicate" -> new String[]{KEY, KEY};
            default -> new String[]{KEY + "," + KEY};
        };
        assertRejected(filter(KEY), exchange("POST", PROFILE, keys), HttpStatus.FORBIDDEN);
    }

    @Test
    void missingConfigurationDisablesOnlyInternalRequests() {
        assertRejected(filter(null), exchange("POST", PROFILE, KEY), HttpStatus.SERVICE_UNAVAILABLE);
    }

    @ParameterizedTest
    @CsvSource({
            "PUT, /member-service/api/internal/profiles/550e8400-e29b-41d4-a716-446655440000",
            "DELETE, /member-service/api/internal/profiles/550e8400-e29b-41d4-a716-446655440000",
            "POST, /member-service/api/internal/nicknames/availability",
            "GET, /member-service/api/internal/unknown",
            "POST, /member-service/api/internal/profiles/not-a-uuid",
            "POST, /member-service/api/internal/profiles/550e8400-e29b-41d4-a716-446655440000/",
            "GET, /member-service/api/internal/nicknames/availability/",
            "GET, /member-service/api/internal;ignored/nicknames/availability",
            "GET, /member-service/api/%69nternal/nicknames/availability",
            "GET, /member-service/api//internal/nicknames/availability",
            "GET, /member-service/api/other/../internal/nicknames/availability",
            "GET, /member-service/api/internal%2Fnicknames/availability"
    })
    void rejectsMethodsUnknownPathsAndNormalizedPathAliases(String method, String path) {
        assertRejected(filter(KEY), exchange(method, path, KEY), HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"lb://board-service", "http://member-service", "missing"})
    void rejectsUntrustedRoutingTarget(String target) {
        var exchange = exchange("POST", PROFILE, KEY);
        if (target.equals("missing")) {
            exchange.getAttributes().remove(GATEWAY_ROUTE_ATTR);
        } else {
            var route = mock(Route.class);
            when(route.getUri()).thenReturn(URI.create(target));
            exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);
        }
        assertRejected(filter(KEY), exchange, HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void publicRequestsStripServiceKeysWithoutAuthenticating() {
        var exchange = exchange("POST", "/auth-service/api/auth/signup/nickname/check", KEY, KEY);
        filter(KEY).filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().getFirst("X-Auth-Service-Key")).isNull();
            return Mono.empty();
        }).block();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    private static AccessIdentityGatewayFilter filter(String key) {
        var issuer = new HmacInternalTokenIssuer(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)),
                Duration.ofMinutes(5), Clock.systemUTC());
        return new AccessIdentityGatewayFilter((token, target) -> {
            throw new AssertionError("Internal requests must not authenticate as users");
        }, new AuthenticateAuthService(key, issuer));
    }

    @ParameterizedTest
    @CsvSource({"credentials, SERVICE_ACCESS_DENIED", "path, INTERNAL_API_ACCESS_DENIED",
            "configuration, SERVICE_AUTH_UNAVAILABLE", "route, SERVICE_ROUTING_UNAVAILABLE"})
    void explainsInternalRequestRejections(String problem, String code) {
        var exchange = exchange(problem.equals("path") ? "DELETE" : "POST", PROFILE, "wrong");
        if (problem.equals("route")) {
            exchange.getAttributes().remove(GATEWAY_ROUTE_ATTR);
        }
        filter(problem.equals("configuration") ? null : KEY).filter(exchange,
                next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getHeaders().getContentType())
                .isEqualTo(org.springframework.http.MediaType.APPLICATION_JSON);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"code\":\"" + code + "\"", "\"message\":")
                .doesNotContain(KEY, SECRET, "wrong");
    }

    private static MockServerWebExchange exchange(String method, String path, String... keys) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.valueOf(method), URI.create(path))
                .header("X-Auth-Service-Key", keys).header("Authorization", "Bearer user-token")
                .header("X-Account-Id", "forged", "forged-again")
                .header("X-Internal-Token", "forged", "forged-again").build());
        var route = mock(Route.class);
        when(route.getUri()).thenReturn(URI.create("lb://member-service"));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);
        return exchange;
    }

    private static void assertRejected(AccessIdentityGatewayFilter filter, MockServerWebExchange exchange,
            HttpStatus status) {
        filter.filter(exchange, next -> Mono.error(new AssertionError("Must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
    }
}
