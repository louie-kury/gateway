package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.application.domain.model.ForwardedIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class MemberReadGatewayFilterTest {

    private static final String MEMBER = "/member-service/api/members/caregiver01";
    private static final String[] READ_PATHS = {MEMBER, MEMBER + "/followers", MEMBER + "/following",
            MEMBER + "/follow-counts"};
    private final AuthenticateRequestUseCase authenticateRequestUseCase = mock(AuthenticateRequestUseCase.class);
    private final AccessIdentityGatewayFilter accessIdentityGatewayFilter = new AccessIdentityGatewayFilter(
            authenticateRequestUseCase, mock(AuthenticateAuthServiceUseCase.class));
    private final AtomicReference<HttpHeaders> forwardedHeaders = new AtomicReference<>();
    private final GatewayFilterChain gatewayFilterChain = (ServerWebExchange serverWebExchange) -> {
        forwardedHeaders.set(serverWebExchange.getRequest().getHeaders());
        return Mono.empty();
    };

    @Test
    void forwardsAnonymousMemberReadsWithoutClientIdentity() {
        for (String path : READ_PATHS) {
            forwardedHeaders.set(null);
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path)
                    .header("X-Account-Id", "client").header("X-Internal-Token", "client"));
            accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
            assertThat(forwardedHeaders.get()).isNotNull();
            assertThat(forwardedHeaders.get().containsHeader("X-Account-Id")).isFalse();
            assertThat(forwardedHeaders.get().containsHeader("X-Internal-Token")).isFalse();
        }
        verifyNoInteractions(authenticateRequestUseCase);
    }

    @Test
    void validatesTokensSuppliedToPublicMemberReads() {
        when(authenticateRequestUseCase.authenticate("test-token", "member-service"))
                .thenReturn(Mono.just(new ForwardedIdentity("verified-account", "signed-for-member")));
        for (String path : READ_PATHS) {
            forwardedHeaders.set(null);
            accessIdentityGatewayFilter.filter(withToken(path, "member-service"), gatewayFilterChain).block();
            assertThat(forwardedHeaders.get().getFirst("X-Account-Id")).isEqualTo("verified-account");
            assertThat(forwardedHeaders.get().getFirst("X-Internal-Token")).isEqualTo("signed-for-member");
        }
    }

    @Test
    void rejectsInvalidTokensOnPublicMemberReads() {
        when(authenticateRequestUseCase.authenticate("test-token", "member-service"))
                .thenReturn(Mono.error(new InvalidAccessTokenException(InvalidAccessTokenException.Reason.INVALID)));
        for (String path : READ_PATHS) {
            MockServerWebExchange exchange = withToken(path, "member-service");
            accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(forwardedHeaders.get()).isNull();
    }

    @Test
    void keepsOwnProfileInternalWritesAndLookalikePathsProtected() {
        for (String path : new String[] {"/member-service/api/members/me", "/member-service/api/members/me/followers",
                "/member-service/api/members/me;v=1", "/member-service/api/members/%6de",
                "/member-service/api/internal/profiles/00000000-0000-0000-0000-000000000000",
                MEMBER + ";v=1", MEMBER + "/followers;v=1", MEMBER + "/followers/extra",
                MEMBER + "/following/target01", MEMBER + "/", "/member-service/api/members//caregiver01"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.method(HttpMethod.GET, URI.create(path)));
            accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isEqualTo(
                    path.contains("/api/internal/") ? HttpStatus.FORBIDDEN : HttpStatus.UNAUTHORIZED);
        }
        for (String path : READ_PATHS) {
            for (HttpMethod method : new HttpMethod[] {HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH,
                    HttpMethod.DELETE, HttpMethod.HEAD}) {
                assertThat(AccessIdentityGatewayFilter.requiresAccessToken(method, path)).as(method + " " + path).isTrue();
            }
        }
        assertThat(forwardedHeaders.get()).isNull();
        verifyNoInteractions(authenticateRequestUseCase);
    }

    private MockServerWebExchange withToken(String path, String service) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get(path).header(HttpHeaders.AUTHORIZATION, "Bearer test-token"));
        Route route = mock(Route.class);
        when(route.getUri()).thenReturn(URI.create("lb://" + service));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);
        return exchange;
    }
}
