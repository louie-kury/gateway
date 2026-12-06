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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "dev"})
@Import(MemoryRevocationConfiguration.class)
class DevelopmentLoginRoutingTests {

    private static final String ACCOUNT = "550e8400-e29b-41d4-a716-446655440000";
    private static final String SECRET = "test-internal-auth-secret-not-for-production-use-256bit";
    private static final KeyPair RSA = Jwts.SIG.RS256.keyPair().build();
    private static final AtomicInteger MEMBER_CALLS = new AtomicInteger();
    private static DisposableServer auth;
    private static DisposableServer member;

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void registerServices(DynamicPropertyRegistry properties) {
        String jwks = "{\"keys\":[" + Jwks.json(Jwks.builder()
                .key((RSAPublicKey) RSA.getPublic()).id("test-key").build()) + "]}";
        auth = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes
                .get("/.well-known/jwks.json", (request, response) -> response
                        .header("Content-Type", "application/json").sendString(Mono.just(jwks)))
                .post("/api/auth/login", (request, response) -> {
                    assertThat(request.requestHeaders().getAll("X-Client-IP")).containsExactly("127.0.0.1");
                    assertThat(request.requestHeaders().get("X-BFF-Internal-Key")).isNull();
                    assertThat(request.requestHeaders().get("X-Account-Id")).isNull();
                    return request.receive().aggregate().asString().flatMap(body -> {
                        if (!"{\"loginId\":\"example\",\"password\":\"test-password\"}".equals(body)) {
                            return response.status(401).send().then();
                        }
                        Instant now = Instant.now();
                        String token = Jwts.builder().header().keyId("test-key").and().subject(ACCOUNT)
                                .issuer("https://auth.dev.example.invalid").audience().add("gateway-dev").and()
                                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(900)))
                                .signWith(RSA.getPrivate(), Jwts.SIG.RS256).compact();
                        return response.header("Content-Type", "application/json")
                                .sendString(Mono.just("{\"data\":{\"accessToken\":\"" + token + "\"}}")).then();
                    });
                })).bindNow();
        member = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes
                .get("/api/members/me", (request, response) -> {
                    MEMBER_CALLS.incrementAndGet();
                    var claims = Jwts.parser()
                            .verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                            .requireIssuer("gateway").requireAudience("member-service").build()
                            .parseSignedClaims(request.requestHeaders().get("X-Internal-Token")).getPayload();
                    assertThat(claims.getSubject()).isEqualTo(ACCOUNT);
                    assertThat(request.requestHeaders().get("X-Account-Id")).isEqualTo(ACCOUNT);
                    return response.sendString(Mono.just("profile"));
                })).bindNow();
        properties.add("gateway.auth.jwks-uri", () -> "http://127.0.0.1:" + auth.port() + "/.well-known/jwks.json");
        properties.add("spring.cloud.discovery.client.simple.instances.auth-service[0].uri",
                () -> "http://127.0.0.1:" + auth.port());
        properties.add("spring.cloud.discovery.client.simple.instances.member-service[0].uri",
                () -> "http://127.0.0.1:" + member.port());
    }

    @AfterAll
    static void stopServices() {
        if (auth != null) {
            auth.disposeNow();
        }
        if (member != null) {
            member.disposeNow();
        }
    }

    @Test
    void logsInWithoutBffAndUsesTheIssuedTokenForAProtectedService() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        var login = client.post().uri("/auth-service/api/auth/login")
                .header("X-Client-IP", "198.51.100.1", "198.51.100.2")
                .header("X-BFF-Internal-Key", "forged")
                .header("X-Account-Id", "forged")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"loginId\":\"example\",\"password\":\"test-password\"}")
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        String token = JsonMapper.builder().build().readTree(login).at("/data/accessToken").asString();
        client.get().uri("/member-service/api/members/me").header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("profile");
        int calls = MEMBER_CALLS.get();
        client.get().uri("/member-service/api/members/me").exchange().expectStatus().isUnauthorized();
        client.get().uri("/member-service/api/members/me").header("Authorization", "Bearer invalid")
                .exchange().expectStatus().isUnauthorized();
        assertThat(MEMBER_CALLS).hasValue(calls);
        client.post().uri("/auth-service/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange().expectStatus().isUnauthorized();
    }
}
