package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

class BffLogoutGatewayTest {

    private static final String LOGOUT = "/auth-service/api/auth/logout";
    private static final String REFRESH = "/auth-service/api/auth/refresh";
    private static final String IDEMPOTENCY_KEY = "test-refresh-operation";
    private static final String BFF_KEY = "test-bff-key";
    private static final String REQUEST_BODY = "{\"refreshToken\":\"test-refresh-token\"}";
    private static final AtomicReference<String> forwardedPath = new AtomicReference<>();
    private static final AtomicReference<String> forwardedBody = new AtomicReference<>();
    private static final AtomicReference<HttpHeaders> forwardedHeaders = new AtomicReference<>();
    private static final AtomicInteger requests = new AtomicInteger();
    private static volatile int status;
    private static volatile boolean disconnect;
    private static volatile String responseBody;
    private static DisposableServer auth;
    private static ReactiveWebServerApplicationContext gateway;
    private static WebClient client;

    @BeforeAll
    static void startServers() {
        auth = startAuth(0);
        gateway = (ReactiveWebServerApplicationContext) new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.REACTIVE).profiles("test")
                .properties("server.port=0", "eureka.client.enabled=false",
                        "spring.cloud.discovery.client.simple.instances.auth-service[0].uri=http://127.0.0.1:"
                                + auth.port())
                .run();
        client = WebClient.create("http://127.0.0.1:" + gateway.getWebServer().getPort());
    }

    private static DisposableServer startAuth(int port) {
        return HttpServer.create().host("127.0.0.1").port(port).handle((request, response) -> {
            requests.incrementAndGet();
            forwardedPath.set(request.uri());
            HttpHeaders headers = new HttpHeaders();
            request.requestHeaders().forEach(entry -> headers.add(entry.getKey(), entry.getValue()));
            forwardedHeaders.set(headers);
            return request.receive().aggregate().asString().flatMap(body -> {
                forwardedBody.set(body);
                if (disconnect) {
                    request.withConnection(connection -> connection.dispose());
                    return Mono.empty();
                }
                return response.status(status).header("Content-Type", "application/json")
                        .header("Cache-Control", "no-store")
                        .sendString(Mono.just(responseBody != null ? responseBody : "{\"status\":" + status + "}")).then();
            });
        }).bindNow();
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
        responseBody = null;
        requests.set(0);
        forwardedPath.set(null);
        forwardedBody.set(null);
        forwardedHeaders.set(null);
    }

    @ParameterizedTest
    @MethodSource("pathsAndAuthorization")
    void forwardsJsonWithoutAccessTokenChecksOrSensitiveHeaders(String path, String authorization) {
        ResponseEntity<String> response = request(path, authorization);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("{\"status\":200}");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(forwardedPath.get()).isEqualTo(path.substring("/auth-service".length()));
        assertThat(forwardedBody.get()).isEqualTo(REQUEST_BODY);
        assertThat(forwardedHeaders.get().get("Idempotency-Key")).containsExactly(IDEMPOTENCY_KEY);
        assertThat(forwardedHeaders.get().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        for (String header : List.of("X-BFF-Internal-Key", "X-Auth-Internal-Key", "Authorization",
                "X-Account-Id", "X-Internal-Token", "X-Auth-Service-Key", "X-Client-IP")) {
            assertThat(forwardedHeaders.get().containsHeader(header)).as(header).isFalse();
        }
        assertThat(requests.get()).isEqualTo(1);
        verifyNoInteractions(gateway.getBean(AuthenticateRequestUseCase.class));
    }

    @ParameterizedTest
    @MethodSource("pathsAndStatuses")
    void preservesAuthStatusAndBodyWithoutRetry(String path, int authStatus) {
        status = authStatus;

        ResponseEntity<String> response = request(path, "");

        assertThat(response.getStatusCode().value()).isEqualTo(authStatus);
        assertThat(response.getBody()).isEqualTo(authStatus == 204 ? null : "{\"status\":" + authStatus + "}");
        assertThat(requests.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGOUT, REFRESH})
    void responseLossIsFailureAndDoesNotRetry(String path) {
        disconnect = true;

        ResponseEntity<String> response = request(path, "");

        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        assertThat(forwardedBody.get()).isEqualTo(REQUEST_BODY);
        assertThat(requests.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGOUT, REFRESH})
    void connectionFailureIsNotSuccessfulTokenRequest(String path) {
        int port = auth.port();
        auth.disposeNow();
        try {
            assertThat(request(path, "").getStatusCode().is5xxServerError()).isTrue();
            assertThat(requests.get()).isZero();
        } finally {
            auth = startAuth(port);
        }
    }

    @ParameterizedTest
    @MethodSource("refreshResponses")
    void preservesNewTokensAndSessionEndReason(int authStatus, String authBody) {
        status = authStatus;
        responseBody = authBody;

        ResponseEntity<String> response = request(REFRESH, "");

        assertThat(response.getStatusCode().value()).isEqualTo(authStatus);
        assertThat(response.getBody()).isEqualTo(authBody);
        assertThat(requests.get()).isEqualTo(1);
    }

    private static Stream<Arguments> refreshResponses() {
        return Stream.of(
                Arguments.of(200, "{\"data\":{\"accessToken\":\"test-new-access\",\"refreshToken\":\"test-new-refresh\"}}"),
                Arguments.of(401, "{\"code\":\"SESSION_COMPROMISED\",\"message\":\"test-session-ended\"}"));
    }

    private static Stream<Arguments> pathsAndAuthorization() {
        return Stream.of(LOGOUT, REFRESH).flatMap(path -> Stream.of("", "Bearer expired-access-token", "invalid")
                .map(authorization -> Arguments.of(path, authorization)));
    }

    private static Stream<Arguments> pathsAndStatuses() {
        return Stream.of(LOGOUT, REFRESH).flatMap(path -> Stream.of(200, 204, 400, 401, 403, 413, 415, 500, 503)
                .map(status -> Arguments.of(path, status)));
    }

    private static ResponseEntity<String> request(String path, String authorization) {
        var request = client.post().uri(path).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", IDEMPOTENCY_KEY)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY)
                .header(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER, "forged", "forged-again")
                .header("X-Account-Id", "forged", "forged-again")
                .header("X-Internal-Token", "forged").header("X-Auth-Service-Key", "forged")
                .header("X-Client-IP", "127.0.0.1");
        if (!authorization.isEmpty()) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.bodyValue(REQUEST_BODY).exchangeToMono(result -> result.toEntity(String.class))
                .block(Duration.ofSeconds(10));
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
            return new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"),
                    BffLoginGatewayFilter.LoginMode.BFF, "test-auth-internal-key");
        }
    }
}
