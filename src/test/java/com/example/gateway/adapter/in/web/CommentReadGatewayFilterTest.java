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

class CommentReadGatewayFilterTest {

    private static final String COMMENTS = "/comment-service/api/posts/example/comments";
    private static final String REPLIES = "/comment-service/api/comments/example/replies";
    private static final String ATTACHMENTS = "/media-service/api/media/attachments";
    private static final String MEDIA = "/media-service/api/media/12345678-90ab-cdef-1234-567890abcdef";
    private final AuthenticateRequestUseCase authenticateRequestUseCase = mock(AuthenticateRequestUseCase.class);
    private final AccessIdentityGatewayFilter accessIdentityGatewayFilter = new AccessIdentityGatewayFilter(
            authenticateRequestUseCase, mock(AuthenticateAuthServiceUseCase.class));
    private final AtomicReference<HttpHeaders> forwardedHeaders = new AtomicReference<>();
    private final GatewayFilterChain gatewayFilterChain = (ServerWebExchange serverWebExchange) -> {
        forwardedHeaders.set(serverWebExchange.getRequest().getHeaders());
        return Mono.empty();
    };

    @Test
    void forwardsAnonymousReadsWithoutIdentityHeaders() {
        for (String path : new String[]{COMMENTS, REPLIES, "/board-service/api/posts", "/board-service/api/posts/example",
                ATTACHMENTS + "?targetType=POST", MEDIA + "/file"}) {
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
    void forwardsVerifiedIdentityWhenTokenIsSupplied() {
        MockServerWebExchange exchange = withToken(REPLIES, "comment-service");
        when(authenticateRequestUseCase.authenticate("test-token", "comment-service"))
                .thenReturn(Mono.just(new ForwardedIdentity("verified-account", "signed-for-comments")));
        accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
        assertThat(forwardedHeaders.get().getFirst("X-Account-Id")).isEqualTo("verified-account");
        assertThat(forwardedHeaders.get().getFirst("X-Internal-Token")).isEqualTo("signed-for-comments");
    }

    @Test
    void forwardsVerifiedIdentityForPostListsAndDetails() {
        when(authenticateRequestUseCase.authenticate("test-token", "board-service"))
                .thenReturn(Mono.just(new ForwardedIdentity("verified-account", "signed-for-board")));
        for (String path : new String[]{"/board-service/api/posts", "/board-service/api/posts/example"}) {
            forwardedHeaders.set(null);
            accessIdentityGatewayFilter.filter(withToken(path, "board-service"), gatewayFilterChain).block();
            assertThat(forwardedHeaders.get().getFirst("X-Account-Id")).isEqualTo("verified-account");
            assertThat(forwardedHeaders.get().getFirst("X-Internal-Token")).isEqualTo("signed-for-board");
        }
    }

    @Test
    void returnsUnauthorizedForInvalidTokenAndAnonymousWrite() {
        MockServerWebExchange exchange = withToken(REPLIES, "comment-service");
        when(authenticateRequestUseCase.authenticate("test-token", "comment-service"))
                .thenReturn(Mono.error(new InvalidAccessTokenException(InvalidAccessTokenException.Reason.INVALID)));
        accessIdentityGatewayFilter.filter(exchange, gatewayFilterChain).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        MockServerWebExchange writeExchange = MockServerWebExchange.from(MockServerHttpRequest.post(COMMENTS));
        accessIdentityGatewayFilter.filter(writeExchange, gatewayFilterChain).block();
        assertThat(writeExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwardedHeaders.get()).isNull();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.PATCH, "/comment-service/api/comments/example")).isTrue();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.DELETE, "/comment-service/api/comments/example")).isTrue();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.PUT, "/comment-service/api/comments/example/like")).isTrue();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.DELETE, "/comment-service/api/comments/example/like")).isTrue();
        assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.GET, "/member-service/api/me")).isTrue();
    }

    @Test
    void validatesSuppliedMediaTokens() {
        for (String path : new String[]{ATTACHMENTS, MEDIA + "/file"}) {
            when(authenticateRequestUseCase.authenticate("test-token", "media-service"))
                    .thenReturn(Mono.just(new ForwardedIdentity("account", "signed-for-media")));
            accessIdentityGatewayFilter.filter(withToken(path, "media-service"), gatewayFilterChain).block();
            assertThat(forwardedHeaders.get().getFirst("X-Internal-Token")).isEqualTo("signed-for-media");
            forwardedHeaders.set(null);
            when(authenticateRequestUseCase.authenticate("test-token", "media-service"))
                    .thenReturn(Mono.error(new InvalidAccessTokenException(InvalidAccessTokenException.Reason.INVALID)));
            MockServerWebExchange invalid = withToken(path, "media-service");
            accessIdentityGatewayFilter.filter(invalid, gatewayFilterChain).block();
            assertThat(invalid.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(forwardedHeaders.get()).isNull();
        }
    }

    @Test
    void protectsOtherMediaOperations() {
        for (String path : new String[]{MEDIA, MEDIA + "/file/extra", ATTACHMENTS + "/internal",
                "/media-service/api/media/invalid/file", "/media-service/api/internal"}) {
            assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.GET, path)).isTrue();
        }
        for (String path : new String[]{ATTACHMENTS, MEDIA + "/file"}) {
            assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.POST, path)).isTrue();
            assertThat(AccessIdentityGatewayFilter.requiresAccessToken(HttpMethod.DELETE, path)).isTrue();
        }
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
