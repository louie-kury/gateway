package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class SocialLoginGatewayFilterTest {

    private static final String SOCIAL_LOGIN = "/auth-service/api/auth/social/login";
    private final AuthenticateRequestUseCase authenticateRequest = mock(AuthenticateRequestUseCase.class);
    private final AuthenticateAuthServiceUseCase authenticateAuthService = mock(AuthenticateAuthServiceUseCase.class);
    private final AccessIdentityGatewayFilter filter = new AccessIdentityGatewayFilter(
            authenticateRequest, authenticateAuthService);
    private final BffLoginGatewayFilter bffFilter = new BffLoginGatewayFilter("test-bff-key", List.of("127.0.0.1"));
    private final AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.set(exchange.getRequest());
        exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
        return Mono.empty();
    };

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer expired-test-token"})
    void forwardsSocialLoginWithoutUserAuthenticationAndRemovesClientIdentity(String authorization) {
        var request = MockServerHttpRequest.post(SOCIAL_LOGIN + "?source=test")
                .header("X-Account-Id", "client")
                .header("X-Internal-Token", "client")
                .header("X-Auth-Service-Key", "client")
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, "client");
        if (!authorization.isEmpty()) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        var exchange = MockServerWebExchange.from(request);

        bffFilter.filter(exchange, next -> filter.filter(next, chain)).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getMethod()).isEqualTo(HttpMethod.POST);
        assertThat(forwarded.get().getURI().getRawPath()).isEqualTo(SOCIAL_LOGIN);
        assertThat(forwarded.get().getURI().getRawQuery()).isEqualTo("source=test");
        for (String header : List.of(
                "X-Account-Id", "X-Internal-Token", "X-Auth-Service-Key", BffLoginGatewayFilter.BFF_KEY_HEADER)) {
            assertThat(forwarded.get().getHeaders().containsHeader(header)).as(header).isFalse();
        }
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE"})
    void rejectsAnonymousRequestsUsingOtherMethods(String method) {
        var exchange = MockServerWebExchange.from(
                MockServerHttpRequest.method(HttpMethod.valueOf(method), SOCIAL_LOGIN));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            SOCIAL_LOGIN + "/",
            SOCIAL_LOGIN + "/extra",
            "/auth-service/api/auth/social//login",
            "/auth-service/api/auth/social/../social/login",
            "/auth-service/api/auth/social/%6cogin",
            "/auth-service/api/auth/social/login;source=test",
            "/member-service/api/auth/social/login",
            "/auth-service/api/auth/accounts/me"
    })
    void keepsSimilarPathsAndExistingAccountApiProtected(String path) {
        var exchange = MockServerWebExchange.from(
                MockServerHttpRequest.method(HttpMethod.POST, URI.create("http://localhost" + path)));
        assertThat(exchange.getRequest().getURI().getRawPath()).isEqualTo(path);

        bffFilter.filter(exchange, next -> filter.filter(next, chain)).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @Test
    void keepsRegularLoginBffAuthenticationRequired() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/auth-service/api/auth/login")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 12345)));

        bffFilter.filter(exchange, next -> filter.filter(next, chain)).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @Test
    void forwardsRegularLoginWithValidBffCredentials() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/auth-service/api/auth/login")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 12345))
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, "test-bff-key")
                .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "192.0.2.10"));

        bffFilter.filter(exchange, next -> filter.filter(next, chain)).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(forwarded.get().getHeaders().getFirst(BffLoginGatewayFilter.CLIENT_IP_HEADER))
                .isEqualTo("192.0.2.10");
        assertThat(forwarded.get().getHeaders().containsHeader(BffLoginGatewayFilter.BFF_KEY_HEADER)).isFalse();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }
}
