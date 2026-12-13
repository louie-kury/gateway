package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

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
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class BffSessionGatewayFilterTest {

    private static final String BFF_KEY = "test-bff-key";
    private static final String AUTH_KEY = "test-auth-internal-key";
    private static final String SESSIONS = "/auth-service/api/auth/bff-sessions";
    private final AuthenticateRequestUseCase authenticateRequest = mock(AuthenticateRequestUseCase.class);
    private final AuthenticateAuthServiceUseCase authenticateAuthService = mock(AuthenticateAuthServiceUseCase.class);
    private final AccessIdentityGatewayFilter accessFilter = new AccessIdentityGatewayFilter(
            authenticateRequest, authenticateAuthService);
    private final AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.set(exchange.getRequest());
        exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
        return Mono.empty();
    };

    @ParameterizedTest
    @ValueSource(strings = {SESSIONS, SESSIONS + "/read", SESSIONS + "/delete"})
    void forwardsBffSessionRequestWithAuthInternalKey(String path) {
        var exchange = exchange(MockServerHttpRequest.post(path)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY)
                .header(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER, "client")
                .header("X-Account-Id", "client"), "auth-service");

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        var headers = forwarded.get().getHeaders();
        assertThat(forwarded.get().getURI().getRawPath()).isEqualTo(path);
        assertThat(headers.get(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER)).containsExactly(AUTH_KEY);
        assertThat(headers.containsHeader(BffLoginGatewayFilter.BFF_KEY_HEADER)).isFalse();
        assertThat(headers.containsHeader(BffLoginGatewayFilter.CLIENT_IP_HEADER)).isFalse();
        assertThat(headers.containsHeader("X-Account-Id")).isFalse();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @Test
    void requiresBffCredentialEvenInDirectLoginMode() {
        var exchange = exchange(MockServerHttpRequest.post(SESSIONS), "auth-service");

        run(filter(BffLoginGatewayFilter.LoginMode.DIRECT), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void rejectsMissingWrongOrDuplicateBffKey() {
        for (var request : List.of(
                MockServerHttpRequest.post(SESSIONS),
                MockServerHttpRequest.post(SESSIONS).header(BffLoginGatewayFilter.BFF_KEY_HEADER, "wrong"),
                MockServerHttpRequest.post(SESSIONS).header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY, BFF_KEY))) {
            var exchange = exchange(request, "auth-service");
            run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void rejectsPeerOutsideAllowedList() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post(SESSIONS)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY)
                .remoteAddress(new InetSocketAddress("10.0.0.9", 12345)));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route("auth-service"));

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {SESSIONS + "/", SESSIONS + ";x=1", "/auth-service/api/auth//bff-sessions",
            "/auth-service/api/auth/bff-sessions%2Fread"})
    void rejectsPathVariants(String path) {
        // URI 템플릿 확장은 '//'와 '%2F'를 바꾸므로 원본 URI를 그대로 쓴다.
        var exchange = exchange(MockServerHttpRequest.method(HttpMethod.POST, URI.create(path))
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY), "auth-service");

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void otherMethodNeedsAccessTokenAndGetsNoAuthInternalKey() {
        var exchange = exchange(MockServerHttpRequest.get(SESSIONS)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY), "auth-service");

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void failsClosedWhenAuthInternalKeyMissing() {
        var exchange = exchange(MockServerHttpRequest.post(SESSIONS)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY), "auth-service");

        run(new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"), BffLoginGatewayFilter.LoginMode.BFF, " "),
                exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void rejectsRouteOtherThanAuthService() {
        var exchange = exchange(MockServerHttpRequest.post(SESSIONS)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY), "member-service");

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void stripsInjectedAuthInternalKeyFromOtherRequests() {
        var exchange = exchange(MockServerHttpRequest.post("/auth-service/api/auth/sign-up")
                .header(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER, "client"), "auth-service");

        run(filter(BffLoginGatewayFilter.LoginMode.BFF), exchange);

        assertThat(forwarded.get().getHeaders().containsHeader(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER))
                .isFalse();
    }

    private BffLoginGatewayFilter filter(BffLoginGatewayFilter.LoginMode mode) {
        return new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"), mode, AUTH_KEY);
    }

    private void run(BffLoginGatewayFilter bffFilter, MockServerWebExchange exchange) {
        bffFilter.filter(exchange, next -> accessFilter.filter(next, chain)).block();
    }

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request, String service) {
        var exchange = MockServerWebExchange.from(request.remoteAddress(new InetSocketAddress("127.0.0.1", 12345)));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route(service));
        return exchange;
    }

    private static Route route(String service) {
        Route route = mock(Route.class);
        org.mockito.Mockito.when(route.getUri()).thenReturn(URI.create("lb://" + service));
        return route;
    }
}
