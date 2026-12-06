package com.example.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Jwks;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest
@ActiveProfiles("test")
@Import(MemoryRevocationConfiguration.class)
class AuthServiceRoutingTests {

    private static final String SERVICE_KEY = "test-only-auth-service-key-not-for-production";
    private static final String SECRET = "test-internal-auth-secret-not-for-production-use-256bit";
    private static final String ACCOUNT = "550e8400-e29b-41d4-a716-446655440000";
    private static final KeyPair RSA = Jwts.SIG.RS256.keyPair().build();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static DisposableServer member;
    private static DisposableServer jwks;

    @DynamicPropertySource
    static void registerServices(DynamicPropertyRegistry properties) {
        member = HttpServer.create().host("127.0.0.1").port(0).handle((request, response) -> {
            CALLS.incrementAndGet();
            assertThat(request.requestHeaders().get("X-Auth-Service-Key")).isNull();
            var claims = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                    .requireIssuer("gateway").requireAudience("member-service").build()
                    .parseSignedClaims(request.requestHeaders().get("X-Internal-Token")).getPayload();
            if (request.uri().startsWith("/api/internal/")) {
                assertThat(claims.getSubject()).isEqualTo("auth-service");
                assertThat(request.requestHeaders().get("X-Account-Id")).isNull();
                assertThat(request.requestHeaders().get("Authorization")).isNull();
                if (request.method().name().equals("POST")) {
                    assertThat(request.uri()).isEqualTo("/api/internal/profiles/" + ACCOUNT);
                    assertThat(claims.get("scope")).isEqualTo("profiles:create");
                    return response.status(201).send(request.receive().retain());
                }
                assertThat(request.uri()).isEqualTo("/api/internal/nicknames/availability?nickname=Hello");
                assertThat(claims.get("scope")).isEqualTo("nicknames:read");
            } else {
                assertThat(request.uri()).isEqualTo("/api/members/me");
                assertThat(claims.getSubject()).isEqualTo(ACCOUNT);
                assertThat(claims).doesNotContainKey("scope");
                assertThat(request.requestHeaders().get("X-Account-Id")).isEqualTo(ACCOUNT);
                if (request.method().name().equals("PATCH")) {
                    return response.send(request.receive().retain());
                }
            }
            return response.sendString(Mono.just("ok"));
        }).bindNow();
        String json = "{\"keys\":[" + Jwks.json(Jwks.builder()
                .key((RSAPublicKey) RSA.getPublic()).id("test-key").build()) + "]}";
        jwks = HttpServer.create().host("127.0.0.1").port(0).handle((request, response) ->
                response.header("Content-Type", "application/json").sendString(Mono.just(json))).bindNow();
        properties.add("gateway.auth-service.key", () -> SERVICE_KEY);
        properties.add("gateway.auth.jwks-uri", () -> "http://127.0.0.1:" + jwks.port());
        properties.add("spring.cloud.discovery.client.simple.instances.member-service[0].uri",
                () -> "http://127.0.0.1:" + member.port());
    }

    @AfterAll
    static void stopServices() {
        if (member != null) {
            member.disposeNow();
        }
        if (jwks != null) {
            jwks.disposeNow();
        }
    }

    @Test
    void routesServiceRequestsAndPreservesUserProfileAuthentication(@Autowired ApplicationContext context) {
        var client = WebTestClient.bindToApplicationContext(context).build();
        String path = "/member-service/api/internal/profiles/" + ACCOUNT;
        client.post().uri(path).header("X-Auth-Service-Key", SERVICE_KEY)
                .header("X-Account-Id", "forged").header("X-Internal-Token", "forged")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"nickname\":\"Hello\"}")
                .exchange().expectStatus().isCreated().expectBody(String.class).isEqualTo("{\"nickname\":\"Hello\"}");
        client.get().uri("/member-service/api/internal/nicknames/availability?nickname=Hello")
                .header("X-Auth-Service-Key", SERVICE_KEY).exchange().expectStatus().isOk();
        Instant now = Instant.now();
        String user = Jwts.builder().header().keyId("test-key").and()
                .issuer("https://auth.dev.example.invalid").audience().add("gateway-dev").and()
                .subject(ACCOUNT).issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(900)))
                .signWith(RSA.getPrivate(), Jwts.SIG.RS256).compact();
        client.get().uri("/member-service/api/members/me").header("Authorization", "Bearer " + user)
                .header("X-Auth-Service-Key", SERVICE_KEY).exchange().expectStatus().isOk();
        client.patch().uri("/member-service/api/members/me").header("Authorization", "Bearer " + user)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"statusMessage\":null}")
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("{\"statusMessage\":null}");
        int calls = CALLS.get();
        client.put().uri(path).header("X-Auth-Service-Key", SERVICE_KEY)
                .exchange().expectStatus().isForbidden();
        client.post().uri(path).header("Authorization", "Bearer " + user).exchange().expectStatus().isForbidden();
        client.post().uri(path).header("X-Auth-Service-Key", "wrong").exchange().expectStatus().isForbidden();
        client.get().uri("/member-service/api/members/me").header("X-Auth-Service-Key", SERVICE_KEY)
                .exchange().expectStatus().isUnauthorized();
        assertThat(CALLS.get()).isEqualTo(calls);
    }
}
