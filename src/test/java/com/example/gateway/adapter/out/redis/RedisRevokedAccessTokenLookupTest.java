package com.example.gateway.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.adapter.in.web.AccessIdentityGatewayFilter;
import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.service.AuthenticateRequestService;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RedisRevokedAccessTokenLookupTest {

    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisRevokedAccessTokenLookup lookup = new RedisRevokedAccessTokenLookup(redis);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesTheRevocationResult(boolean revoked) {
        when(redis.hasKey("auth:revoked:test-jti")).thenReturn(Mono.just(revoked));
        StepVerifier.create(lookup.isRevoked("test-jti")).expectNext(revoked).verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void convertsConnectionAndTimeoutFailuresAndPreservesTheirCause(boolean timeout) {
        RuntimeException cause = timeout
                ? new QueryTimeoutException("test timeout") : new RedisConnectionFailureException("test connection");
        when(redis.hasKey("auth:revoked:test-jti")).thenReturn(Mono.error(cause));
        StepVerifier.create(lookup.isRevoked("test-jti")).expectErrorSatisfies(error ->
                assertThat(error).isInstanceOf(AccessTokenVerificationUnavailableException.class)
                        .hasCause(cause)).verify();
    }

    @Test
    void doesNotDisguiseProgrammingErrorsAsAnAuthenticationOutage() {
        var cause = new InvalidDataAccessApiUsageException("test usage");
        when(redis.hasKey("auth:revoked:test-jti")).thenReturn(Mono.error(cause));
        StepVerifier.create(lookup.isRevoked("test-jti")).expectErrorMatches(error -> error == cause).verify();
    }

    @Test
    void returns503WithoutIssuingOrForwardingOnRedisFailure() {
        when(redis.hasKey("auth:revoked:test-jti"))
                .thenReturn(Mono.error(new RedisConnectionFailureException("sensitive-test-detail")));
        var service = new AuthenticateRequestService(
                token -> Mono.just(new AccessIdentity("account", "test-jti")), lookup,
                (account, target) -> {
                    throw new AssertionError("must not issue an internal token");
                });
        var filter = new AccessIdentityGatewayFilter(service, (key, scope) -> {
            throw new AssertionError("must not authenticate a service");
        });
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/member-service/api/members/me")
                .header("Authorization", "Bearer test-token"));
        var route = mock(Route.class);
        when(route.getUri()).thenReturn(URI.create("lb://member-service"));
        exchange.getAttributes().put(GATEWAY_ROUTE_ATTR, route);

        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo(
                "{\"code\":\"AUTH_SERVICE_UNAVAILABLE\","
                        + "\"message\":\"로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.\"}");
    }
}
