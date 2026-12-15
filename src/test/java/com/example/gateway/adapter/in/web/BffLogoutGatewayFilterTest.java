package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class BffLogoutGatewayFilterTest {

    private static final String LOGOUT = "/auth-service/api/auth/logout";
    private static final String REFRESH = "/auth-service/api/auth/refresh";
    private static final String BFF_KEY = "test-bff-key";
    private final AuthenticateRequestUseCase authenticateRequest = mock(AuthenticateRequestUseCase.class);
    private final AuthenticateAuthServiceUseCase authenticateAuthService = mock(AuthenticateAuthServiceUseCase.class);
    private final AccessIdentityGatewayFilter accessFilter = new AccessIdentityGatewayFilter(
            authenticateRequest, authenticateAuthService);
    private final AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.set(exchange.getRequest());
        return exchange.getResponse().setComplete();
    };

    @ParameterizedTest
    @MethodSource("pathsAndLoginModes")
    void forwardsWithoutAccessTokenOrAuthInternalKeyInBothLoginModes(String path, BffLoginGatewayFilter.LoginMode mode) {
        var exchange = exchange(request(path), "127.0.0.1", "auth-service");

        run(new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"), mode), exchange);

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getHeaders().containsHeader(BffLoginGatewayFilter.AUTH_INTERNAL_KEY_HEADER))
                .isFalse();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @ParameterizedTest
    @MethodSource("pathsAndLoginModes")
    void rejectsMissingWrongAndDuplicateKeysInBothLoginModes(String path, BffLoginGatewayFilter.LoginMode mode) {
        for (var builder : List.of(MockServerHttpRequest.post(path),
                MockServerHttpRequest.post(path).header(BffLoginGatewayFilter.BFF_KEY_HEADER, "wrong"),
                request(path).header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY))) {
            var exchange = exchange(builder, "127.0.0.1", "auth-service");

            run(new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"), mode), exchange);

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(forwarded.get()).isNull();
        verifyNoInteractions(authenticateRequest, authenticateAuthService);
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGOUT, REFRESH})
    void rejectsUntrustedOrMissingPeerDespiteForwardedHeaders(String path) {
        for (String peer : List.of("10.0.0.9", "missing")) {
            var exchange = exchange(request(path)
                    .header("X-Forwarded-For", "127.0.0.1").header("X-Real-IP", "127.0.0.1")
                    .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "127.0.0.1"), peer, "auth-service");

            run(filter(), exchange);

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(forwarded.get()).isNull();
    }

    @ParameterizedTest
    @MethodSource("pathsAndLoginModes")
    void failsClosedWhenBffConfigurationIsMissing(String path, BffLoginGatewayFilter.LoginMode mode) {
        for (var filter : List.of(
                new BffLoginGatewayFilter(" ", List.of("127.0.0.1"), mode),
                new BffLoginGatewayFilter(BFF_KEY, List.of(), mode))) {
            var exchange = exchange(request(path), "127.0.0.1", "auth-service");

            run(filter, exchange);

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        assertThat(forwarded.get()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGOUT + "/", LOGOUT + ";x=1", "/auth-service/api/auth//logout",
            "/auth-service/api/auth/./logout", "/auth-service/api/auth/other/../logout",
            "/auth-service/api/auth/%6Cogout", "/auth-service/api/auth%2Flogout",
            REFRESH + "/", REFRESH + ";x=1", "/auth-service/api/auth//refresh",
            "/auth-service/api/auth/./refresh", "/auth-service/api/auth/other/../refresh",
            "/auth-service/api/auth/%72efresh", "/auth-service/api/auth%2Frefresh"})
    void rejectsNormalizedPathVariants(String path) {
        var exchange = exchange(request(path), "127.0.0.1", "auth-service");

        run(filter(), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forwarded.get()).isNull();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.POST, path)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("pathsAndOtherMethods")
    void otherMethodsStillRequireAccessToken(String path, String method) {
        var exchange = exchange(MockServerHttpRequest.method(HttpMethod.valueOf(method), URI.create(path))
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY), "127.0.0.1", "auth-service");

        run(filter(), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGOUT, REFRESH})
    void rejectsWrongOrMissingAuthRoute(String path) {
        var wrongRoute = exchange(request(path), "127.0.0.1", "member-service");
        var missingRoute = exchange(request(path), "127.0.0.1", "auth-service");
        missingRoute.getAttributes().remove(GATEWAY_ROUTE_ATTR);
        var wrongScheme = exchange(request(path), "127.0.0.1", "auth-service");
        wrongScheme.getAttributes().put(GATEWAY_ROUTE_ATTR,
                Route.async().id("wrong-scheme").uri("https://auth-service").predicate(next -> true).build());
        for (var exchange : List.of(wrongRoute, missingRoute, wrongScheme)) {
            run(filter(), exchange);

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        assertThat(forwarded.get()).isNull();
    }

    private static Stream<Arguments> pathsAndLoginModes() {
        return Stream.of(LOGOUT, REFRESH).flatMap(path -> Stream.of(BffLoginGatewayFilter.LoginMode.values())
                .map(mode -> Arguments.of(path, mode)));
    }

    private static Stream<Arguments> pathsAndOtherMethods() {
        return Stream.of(LOGOUT, REFRESH).flatMap(path -> Stream.of("GET", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
                .map(method -> Arguments.of(path, method)));
    }

    private BffLoginGatewayFilter filter() {
        return new BffLoginGatewayFilter(BFF_KEY, List.of("127.0.0.1"));
    }

    private void run(BffLoginGatewayFilter filter, MockServerWebExchange exchange) {
        filter.filter(exchange, next -> accessFilter.filter(next, chain)).block();
    }

    private static MockServerHttpRequest.BodyBuilder request(String path) {
        // URI 템플릿 확장으로 경로 변형이 사라지지 않도록 원본 URI를 사용한다.
        return MockServerHttpRequest.method(HttpMethod.POST, URI.create(path))
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, BFF_KEY);
    }

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request,
            String peer, String service) {
        if (!"missing".equals(peer)) {
            request.remoteAddress(new InetSocketAddress(peer, 12345));
        }
        var exchange = MockServerWebExchange.from(request);
        Route route = mock(Route.class);
        when(route.getUri()).thenReturn(URI.create("lb://" + service));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);
        return exchange;
    }
}
