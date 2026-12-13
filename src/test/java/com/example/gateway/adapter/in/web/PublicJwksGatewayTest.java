package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

class PublicJwksGatewayTest {

    private static final String JWKS_PATH = "/.well-known/jwks.json";
    private static final String JWKS = """
            {"keys":[{"kty":"RSA","kid":"test-key","use":"sig","alg":"RS256","n":"AQAB","e":"AQAB"}]}
            """.strip();
    private static final AtomicReference<String> forwardedPath = new AtomicReference<>();
    private static final AtomicReference<HttpHeaders> forwardedHeaders = new AtomicReference<>();
    private static final AtomicReference<String> body = new AtomicReference<>(JWKS);
    private static volatile int status = 200;
    private static volatile boolean disconnect;
    private static DisposableServer auth;
    private static ReactiveWebServerApplicationContext gateway;
    private static WebClient client;

    @BeforeAll
    static void startServers() {
        auth = HttpServer.create().host("127.0.0.1").port(0).handle((request, response) -> {
            if (disconnect) {
                request.withConnection(connection -> connection.dispose());
                return Mono.empty();
            }
            forwardedPath.set(request.uri());
            HttpHeaders headers = new HttpHeaders();
            request.requestHeaders().forEach(entry -> headers.add(entry.getKey(), entry.getValue()));
            forwardedHeaders.set(headers);
            return response.status(status).header("Content-Type", "application/json")
                    .header("Cache-Control", "no-store").sendString(Mono.just(body.get()));
        }).bindNow();
        gateway = (ReactiveWebServerApplicationContext) new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.REACTIVE).profiles("test")
                .properties("server.port=0", "eureka.client.enabled=false",
                        "spring.cloud.discovery.client.simple.instances.auth-service[0].uri=http://127.0.0.1:"
                                + auth.port())
                .run();
        client = WebClient.create("http://127.0.0.1:" + gateway.getWebServer().getPort());
    }

    @AfterAll
    static void stopServers() {
        if (gateway != null) {
            gateway.close();
        }
        if (auth != null) {
            auth.disposeNow();
        }
    }

    @BeforeEach
    void resetAuth() {
        status = 200;
        disconnect = false;
        body.set(JWKS);
        forwardedPath.set(null);
        forwardedHeaders.set(null);
    }

    @Test
    void forwardsAnonymousJwksWithOriginalPathAndWithoutClientIdentity() {
        ResponseEntity<String> response = client.get().uri(JWKS_PATH + "?version=1")
                .header("X-Account-Id", "forged").header("X-Internal-Token", "forged")
                .header("X-Auth-Service-Key", "forged").header("X-BFF-Internal-Key", "forged")
                .exchangeToMono(result -> result.toEntity(String.class)).block(Duration.ofSeconds(10));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo(JWKS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE)).isEqualTo("application/json");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(forwardedPath.get()).isEqualTo(JWKS_PATH + "?version=1");
        for (String header : List.of("X-Account-Id", "X-Internal-Token", "X-Auth-Service-Key", "X-BFF-Internal-Key")) {
            assertThat(forwardedHeaders.get().containsHeader(header)).as(header).isFalse();
        }
        verifyNoInteractions(gateway.getBean(AuthenticateRequestUseCase.class));
    }

    @Test
    void doesNotRouteOtherMethodsOrSimilarPaths() {
        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH,
                HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.OPTIONS)) {
            assertThat(request(method, JWKS_PATH).getStatusCode().value()).as(method.name()).isEqualTo(404);
            assertThat(AccessIdentityGatewayFilter.requiresAccessToken(method, JWKS_PATH)).isTrue();
        }
        for (String path : List.of(JWKS_PATH + "/", JWKS_PATH + "/extra", "/.well-known/other",
                "/auth-service/.well-known/jwks.json", "/internal/auth/sessions/check")) {
            assertThat(request(HttpMethod.GET, path).getStatusCode().value()).as(path).isEqualTo(404);
            assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.GET, path)).isTrue();
        }
        assertThat(request(HttpMethod.GET, "/auth-service/api/auth/accounts/me").getStatusCode().value())
                .isEqualTo(401);
        assertThat(forwardedPath.get()).isNull();
    }

    @Test
    void preservesAuthErrorsAndMalformedBodyWithoutInventingSuccessfulJwks() {
        for (int authStatus : List.of(404, 500, 503)) {
            status = authStatus;
            body.set("{\"error\":\"unavailable\"}");
            ResponseEntity<String> response = request(HttpMethod.GET, JWKS_PATH);
            assertThat(response.getStatusCode().value()).isEqualTo(authStatus);
            assertThat(response.getBody()).isEqualTo(body.get());
        }
        status = 200;
        body.set("invalid-json");
        assertThat(request(HttpMethod.GET, JWKS_PATH).getBody()).isEqualTo("invalid-json");
    }

    private static ResponseEntity<String> request(HttpMethod method, String path) {
        return client.method(method).uri(path).exchangeToMono(result -> result.toEntity(String.class))
                .block(Duration.ofSeconds(10));
    }

    @Test
    void doesNotReturnSuccessfulJwksWhenAuthDisconnects() {
        disconnect = true;
        ResponseEntity<String> response = request(HttpMethod.GET, JWKS_PATH);
        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        assertThat(response.getBody()).doesNotContain("\"keys\"");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestConfiguration {
        @Bean
        AuthenticateRequestUseCase authenticateRequest() {
            return mock(AuthenticateRequestUseCase.class);
        }

        @Bean
        AccessIdentityGatewayFilter accessIdentityFilter(AuthenticateRequestUseCase authenticateRequest) {
            return new AccessIdentityGatewayFilter(authenticateRequest, mock(AuthenticateAuthServiceUseCase.class));
        }

        @Bean
        BffLoginGatewayFilter bffLoginFilter() {
            return new BffLoginGatewayFilter("", List.of());
        }
    }
}
