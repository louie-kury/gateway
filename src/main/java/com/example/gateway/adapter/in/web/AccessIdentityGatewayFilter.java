package com.example.gateway.adapter.in.web;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class AccessIdentityGatewayFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessIdentityGatewayFilter.class);

    public static final String ACCOUNT_ID_HEADER = "X-Account-Id";
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> PUBLIC_AUTH_POST_PATHS = Set.of(
            "/auth-service/api/auth/sign-up",
            "/auth-service/api/auth/login",
            "/auth-service/api/auth/signup/caregiver",
            "/auth-service/api/auth/signup/login-id/check",
            "/auth-service/api/auth/signup/nickname/check",
            "/auth-service/api/auth/signup/email/code",
            "/auth-service/api/auth/signup/email/verify",
            "/auth-service/api/auth/signup/email/proof/revoke");
    private static final Pattern PUBLIC_POST_PATH = Pattern.compile("/board-service/api/posts(?:/[a-zA-Z0-9_-]+)?");

    private final AuthenticateRequestUseCase authenticateRequest;

    public AccessIdentityGatewayFilter(AuthenticateRequestUseCase authenticateRequest) {
        this.authenticateRequest = authenticateRequest;
    }

    @Override
    public int getOrder() {
        return -100;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (!requiresAccessToken(request)) {
            return chain.filter(withoutClientIdentity(exchange, null, null));
        }
        var authorization = request.getHeaders().get(HttpHeaders.AUTHORIZATION);
        String token = authorization == null || authorization.size() != 1
                ? null : bearerToken(authorization.get(0));
        if (token == null) {
            return unauthorized(exchange);
        }
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        String targetService = route != null && "lb".equals(route.getUri().getScheme())
                ? route.getUri().getHost() : null;
        if (targetService == null || targetService.isBlank()) {
            return unavailable(exchange);
        }
        return authenticateRequest.authenticate(token, targetService)
                .onErrorResume(InvalidAccessTokenException.class,
                        error -> unauthorized(exchange).then(Mono.empty()))
                .onErrorResume(AccessTokenVerificationUnavailableException.class,
                        error -> unavailable(exchange).then(Mono.empty()))
                .flatMap(identity -> {
                    log.info("사용자 키 전달: 액세스 토큰 sub={} 를 X-Account-Id 와 서명한 X-Internal-Token 으로 바꿔 "
                                    + "{} {} 에 전달",
                            identity.accountId(), request.getMethod(), request.getURI().getPath());
                    return chain.filter(
                            withoutClientIdentity(exchange, identity.accountId(), identity.internalToken()));
                });
    }

    static boolean requiresAccessToken(ServerHttpRequest request) {
        String path = request.getURI().getRawPath();
        if (isPublicInfrastructure(path)) {
            return false;
        }
        if (HttpMethod.GET.equals(request.getMethod())
                && ("/board-service/api/boards".equals(path) || PUBLIC_POST_PATH.matcher(path).matches())) {
            return false;
        }
        if (HttpMethod.POST.equals(request.getMethod())
                && PUBLIC_AUTH_POST_PATHS.contains(path)) {
            return false;
        }
        return true;
    }

    private static boolean isPublicInfrastructure(String path) {
        return path.equals("/swagger-ui")
                || path.startsWith("/swagger-ui/")
                || path.equals("/swagger-ui.html")
                || path.equals("/swagger-services-config")
                || path.equals("/actuator/health")
                || path.startsWith("/actuator/health/");
    }

    private static String bearerToken(String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            return null;
        }
        String token = authorization.substring(BEARER_PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }

    private static ServerWebExchange withoutClientIdentity(
            ServerWebExchange exchange, String accountId, String internalToken) {
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(ACCOUNT_ID_HEADER);
                    headers.remove(INTERNAL_TOKEN_HEADER);
                    if (accountId != null) {
                        headers.set(ACCOUNT_ID_HEADER, accountId);
                        headers.set(INTERNAL_TOKEN_HEADER, internalToken);
                    }
                })
                .build();
        return exchange.mutate().request(request).build();
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange) {
        byte[] body = "{\"code\":\"UNAUTHORIZED\",\"message\":\"인증이 필요합니다.\"}"
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    private static Mono<Void> unavailable(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        return exchange.getResponse().setComplete();
    }
}
