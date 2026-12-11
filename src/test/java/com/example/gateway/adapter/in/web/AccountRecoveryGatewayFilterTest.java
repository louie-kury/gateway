package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class AccountRecoveryGatewayFilterTest {

    private final AuthenticateRequestUseCase authenticateRequestUseCase = mock(AuthenticateRequestUseCase.class);
    private final AccessIdentityGatewayFilter accessIdentityGatewayFilter = new AccessIdentityGatewayFilter(
            authenticateRequestUseCase, mock(AuthenticateAuthServiceUseCase.class));
    private final AtomicReference<HttpHeaders> forwardedHeaders = new AtomicReference<>();
    private final GatewayFilterChain gatewayFilterChain = (ServerWebExchange serverWebExchange) -> {
        forwardedHeaders.set(serverWebExchange.getRequest().getHeaders());
        return Mono.empty();
    };

    @Test
    void forwardsAnonymousAccountRecoveryRequestsWithoutIdentityHeaders() {
        for (String path : new String[]{
                "/auth-service/api/auth/find-login-id",
                "/auth-service/api/auth/password-reset/code",
                "/auth-service/api/auth/password-reset/verify",
                "/auth-service/api/auth/password-reset/confirm"}) {
            forwardedHeaders.set(null);
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path)
                    .header("X-Account-Id", "client").header("X-Internal-Token", "client"));
            accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isNull();
            assertThat(forwardedHeaders.get()).as(path).isNotNull();
            assertThat(forwardedHeaders.get().containsHeader("X-Account-Id")).isFalse();
            assertThat(forwardedHeaders.get().containsHeader("X-Internal-Token")).isFalse();
        }
        verifyNoInteractions(authenticateRequestUseCase);
    }
}
