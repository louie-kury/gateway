package com.example.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.adapter.in.web.AccessIdentityGatewayFilter;
import com.example.gateway.adapter.in.web.BffLoginGatewayFilter;
import com.example.gateway.config.GatewayAuthProperties;
import com.example.gateway.config.GatewayBffProperties;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import io.jsonwebtoken.security.Jwks;
import java.nio.charset.StandardCharsets;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(MemoryRevocationConfiguration.class)
class GatewayApplicationTests {

    private static final KeyPair KEY = Jwts.SIG.RS256.keyPair().build();
    private static DisposableServer jwks;
    private static final AtomicInteger LOGIN_CALLS = new AtomicInteger();
    private static final AtomicReference<String> CLIENT_IP = new AtomicReference<>();
    private static final AtomicBoolean BFF_KEY_FORWARDED = new AtomicBoolean();
    private static final AtomicBoolean CLIENT_IDENTITY_FORWARDED = new AtomicBoolean();

    @DynamicPropertySource
    static void registerJwks(DynamicPropertyRegistry properties) {
        var body = "{\"keys\":[" + Jwks.json(Jwks.builder().key((RSAPublicKey) KEY.getPublic())
                .id("test-key").build()) + "]}";
        jwks = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes.get("/jwks",
                (request, response) -> response.header("Content-Type", "application/json")
                        .sendString(Mono.just(body)))
                .post("/api/auth/login", (request, response) -> {
                    LOGIN_CALLS.incrementAndGet();
                    CLIENT_IP.set(request.requestHeaders().get(BffLoginGatewayFilter.CLIENT_IP_HEADER));
                    BFF_KEY_FORWARDED.set(request.requestHeaders().contains(BffLoginGatewayFilter.BFF_KEY_HEADER));
                    CLIENT_IDENTITY_FORWARDED.set(
                            request.requestHeaders().contains(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER)
                            || request.requestHeaders().contains(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER));
                    return response.header("Cache-Control", "no-store").sendString(Mono.just("auth-response"));
                })).bindNow();
        properties.add("gateway.auth.jwks-uri", () -> "http://127.0.0.1:" + jwks.port() + "/jwks");
        properties.add("spring.cloud.discovery.client.simple.instances.auth-service[0].uri",
                () -> "http://127.0.0.1:" + jwks.port());
    }

    @AfterAll
    static void stopJwks() {
        if (jwks != null) {
            jwks.disposeNow();
        }
    }

    @Autowired
    private RouteLocator routeLocator;

    @Autowired
    private AccessIdentityGatewayFilter identityFilter;

    @Autowired
    private GatewayAuthProperties authProperties;

    @Autowired
    private BffLoginGatewayFilter bffFilter;

    @Autowired
    private GatewayBffProperties bffProperties;

    @Value("${local.server.port}")
    private int port;

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "POST, /auth-service/api/auth/login, /api/auth/login, false",
            "POST, /auth-service/api/auth/signup/email/code, /api/auth/signup/email/code, false",
            "POST, /auth-service/api/auth/signup/caregiver, /api/auth/signup/caregiver, false",
            "GET, /member-service/api/members/me, /api/members/me, true",
            "GET, /board-service/api/boards, /api/boards, false",
            "GET, /board-service/api/posts/42, /api/posts/42, false",
            "GET, /pet-service/api/pets, /api/pets, true",
            "GET, /media-service/api/media, /api/media, true",
            "POST, /comment-service/api/comment, /api/comment, true",
            "GET, /notification-service/api/notifications, /api/notifications, true",
            "GET, /moderation-service/api/reports, /api/reports, true"
    })
    void routesToOwningService(String method, String externalPath, String internalPath, boolean protectedPath) {
        var exchange = MockServerWebExchange.from(
                MockServerHttpRequest.method(HttpMethod.valueOf(method), externalPath + "?page=1")
                    .remoteAddress(new InetSocketAddress("127.0.0.1", 41234))
                    .header(BffLoginGatewayFilter.BFF_KEY_HEADER, bffProperties.getInternalKey())
                    .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "198.51.100.42")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
                    .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged-account", "another-account")
                    .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged-token", "another-token")
                    .body("payload"));
        var routes = matchingRoutes(exchange).collectList().block();
        assertThat(routes).as("matching routes for %s", externalPath).hasSize(1);
        Route route = routes.get(0);
        exchange.getAttributes().put(
                org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        String serviceId = externalPath.split("/")[1];
        assertThat(route.getId()).isEqualTo(serviceId);
        assertThat(route.getUri().toString()).isEqualTo("lb://" + serviceId);
        var forwardedExchange = new AtomicReference<ServerWebExchange>();
        GatewayFilterChain chain = forwarded -> {
            forwardedExchange.set(forwarded);
            return Mono.empty();
        };
        var filters = route.getFilters();
        for (int i = filters.size() - 1; i >= 0; i--) {
            var filter = filters.get(i);
            var next = chain;
            chain = current -> filter.filter(current, next);
        }
        var routingChain = chain;
        bffFilter.filter(exchange, next -> identityFilter.filter(next, routingChain)).block();
        assertThat(forwardedExchange.get()).isNotNull();
        var request = forwardedExchange.get().getRequest();
        assertThat(request.getURI().getRawPath()).isEqualTo(internalPath);
        assertThat(request.getURI().getRawQuery()).isEqualTo("page=1");
        assertThat(request.getMethod()).isEqualTo(HttpMethod.valueOf(method));
        assertThat(request.getHeaders().get(BffLoginGatewayFilter.BFF_KEY_HEADER)).isNull();
        var body = org.springframework.core.io.buffer.DataBufferUtils.join(request.getBody()).block();
        assertThat(body.toString(StandardCharsets.UTF_8)).isEqualTo("payload");
        org.springframework.core.io.buffer.DataBufferUtils.release(body);
        assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo(exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (protectedPath) {
            assertThat(request.getHeaders().get(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER)).hasSize(1);
            assertThat(request.getHeaders().get(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER)).hasSize(1);
            assertThat(request.getHeaders().getFirst(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER))
                    .isEqualTo("account-uuid");
            var key = Keys.hmacShaKeyFor(authProperties.getInternalTokenSecret().getBytes(StandardCharsets.UTF_8));
            var claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(request.getHeaders().getFirst(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER))
                    .getPayload();
            assertThat(claims.getSubject()).isEqualTo("account-uuid");
            assertThat(claims.getIssuer()).isEqualTo("gateway");
            assertThat(claims.getAudience()).containsExactly(serviceId);
            assertThat(claims.get("accountId", String.class)).isEqualTo("account-uuid");
        } else {
            assertThat(request.getHeaders().getFirst(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER)).isNull();
            assertThat(request.getHeaders().getFirst(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER)).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/matching-service/api/consultations",
            "/clinic-service/api/hospitals", "/unknown-service/api/boards",
            "/api/boards", "/api/auth/login", "/auth-service/api/boards",
            "/member-service/actuator", "/board-service/actuator"
    })
    void hasNoBusinessRouteForUnregisteredPaths(String path) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
        assertThat(matchingRoutes(exchange).collectList().block()).isEmpty();
    }

    @Test
    void actualHttpLoginUsesTheConnectedPeerAndDeliversOnlyValidatedIdentityHeaders() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        int callsBefore = LOGIN_CALLS.get();
        client.post().uri("/auth-service/api/auth/login")
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, bffProperties.getInternalKey())
                .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "2001:db8::42")
                .header("Forwarded", "for=192.0.2.99;proto=https")
                .header("X-Forwarded-For", "192.0.2.99")
                .header(AccessIdentityGatewayFilter.ACCOUNT_ID_HEADER, "forged")
                .header(AccessIdentityGatewayFilter.INTERNAL_TOKEN_HEADER, "forged")
                .bodyValue("payload").exchange().expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody(String.class).isEqualTo("auth-response");
        assertThat(LOGIN_CALLS).hasValue(callsBefore + 1);
        assertThat(CLIENT_IP.get()).isEqualTo("2001:db8::42");
        assertThat(BFF_KEY_FORWARDED).isFalse();
        assertThat(CLIENT_IDENTITY_FORWARDED).isFalse();

        client.post().uri("/auth-service/api/auth/login")
                .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "198.51.100.42")
                .exchange().expectStatus().isForbidden();
        client.post().uri("/auth-service/api/auth/login")
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, bffProperties.getInternalKey())
                .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "198.51.100.42,192.0.2.99")
                .exchange().expectStatus().isForbidden();
        client.post().uri(URI.create("http://127.0.0.1:" + port + "/auth-service/api/auth/%6cogin"))
                .exchange().expectStatus().isForbidden();
        client.post().uri("/auth-service/api/auth/login;ignored=1")
                .exchange().expectStatus().isForbidden();
        assertThat(LOGIN_CALLS).hasValue(callsBefore + 1);
    }

    @Test
    void malformedJwtHeaderReturns401() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer a!aa.e30.signature")
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("ACCESS_TOKEN_INVALID")
                .jsonPath("$.message").isEqualTo("로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요.");
    }

    @Test
    void expiredTokenExplainsThatLoginIsRequiredAgainOverHttp() {
        String token = Jwts.builder().header().keyId("test-key").and()
                .subject("account-uuid").issuer(authProperties.getIssuer())
                .audience().add(authProperties.getAudience()).and()
                .issuedAt(Date.from(Instant.now().minusSeconds(900)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .signWith(KEY.getPrivate(), Jwts.SIG.RS256).compact();
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/member-service/api/members/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("ACCESS_TOKEN_EXPIRED")
                .jsonPath("$.message").isEqualTo("로그인이 만료되었습니다. 다시 로그인해 주세요.");
    }

    private String accessToken() {
        return Jwts.builder()
                .header().keyId("test-key").and()
                .subject("account-uuid")
                .issuer(authProperties.getIssuer())
                .audience().add(authProperties.getAudience()).and()
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(KEY.getPrivate(), Jwts.SIG.RS256)
                .compact();
    }

    private Flux<Route> matchingRoutes(MockServerWebExchange exchange) {
        return routeLocator.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange));
    }

}
