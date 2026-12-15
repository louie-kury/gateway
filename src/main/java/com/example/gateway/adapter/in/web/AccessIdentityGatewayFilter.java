package com.example.gateway.adapter.in.web;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.InvalidServiceCredentialException;
import com.example.gateway.application.domain.model.ServiceAuthenticationUnavailableException;
import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class AccessIdentityGatewayFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessIdentityGatewayFilter.class);

    public static final String ACCOUNT_ID_HEADER = "X-Account-Id";
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    public static final String AUTH_SERVICE_KEY_HEADER = "X-Auth-Service-Key";
    private static final Pattern PUBLIC_MEMBER_PATH = Pattern.compile(
            "/member-service/api/members/(?!me(?:/|$))[^/;%]+(/(followers|following|follow-counts))?");
    private static final String MEMBER_INTERNAL_PATH = "/member-service/api/internal";
    private static final Pattern PROFILE_PATH = Pattern.compile(
            MEMBER_INTERNAL_PATH + "/profiles/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                    + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final String NICKNAME_PATH = MEMBER_INTERNAL_PATH + "/nicknames/availability";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> PUBLIC_AUTH_POST_PATHS = Set.of(
            "/auth-service/api/auth/sign-up",
            "/auth-service/api/auth/login",
            "/auth-service/api/auth/social/login",
            // 로그아웃은 BFF 서버 자격으로 보호하고 Refresh Token 검증은 Auth에 맡긴다.
            "/auth-service/api/auth/logout",
            "/auth-service/api/auth/refresh",
            // BFF 세션 API는 사용자 토큰 대신 BffLoginGatewayFilter의 서버 자격으로 보호한다.
            "/auth-service/api/auth/bff-sessions",
            "/auth-service/api/auth/bff-sessions/read",
            "/auth-service/api/auth/bff-sessions/delete",
            "/auth-service/api/auth/signup/caregiver",
            "/auth-service/api/auth/signup/login-id/check",
            "/auth-service/api/auth/signup/nickname/check",
            "/auth-service/api/auth/signup/email/code",
            "/auth-service/api/auth/signup/email/verify",
            "/auth-service/api/auth/signup/email/proof/revoke",
            "/auth-service/api/auth/find-login-id",
            "/auth-service/api/auth/password-reset/code",
            "/auth-service/api/auth/password-reset/verify",
            "/auth-service/api/auth/password-reset/confirm");
    private static final Pattern PUBLIC_POST_PATH = Pattern.compile("/board-service/api/posts(?:/[a-zA-Z0-9_-]+)?");
    private static final Pattern MEDIA_FILE_PATH = Pattern.compile(
            "/media-service/api/media/[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/file");

    private final AuthenticateRequestUseCase authenticateRequest;
    private final AuthenticateAuthServiceUseCase authenticateAuthService;

    public AccessIdentityGatewayFilter(AuthenticateRequestUseCase authenticateRequest,
            AuthenticateAuthServiceUseCase authenticateAuthService) {
        this.authenticateRequest = authenticateRequest;
        this.authenticateAuthService = authenticateAuthService;
    }

    @Override
    public int getOrder() {
        return -100;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (isMemberInternalRequest(request)) {
            return authenticateServiceRequest(exchange, chain);
        }
        HttpMethod method = request.getMethod();
        String path = request.getURI().getRawPath();
        List<String> authorization = request.getHeaders().get(HttpHeaders.AUTHORIZATION);
        if (!requiresAccessToken(method, path) && (authorization == null || !acceptsOptionalAccessToken(method, path))) {
            return chain.filter(withoutClientIdentity(exchange, null, null));
        }
        if (authorization == null) {
            return GatewayError.LOGIN_REQUIRED.writeTo(exchange);
        }
        String token = authorization.size() != 1
                ? null : bearerToken(authorization.get(0));
        if (token == null) {
            return GatewayError.ACCESS_TOKEN_INVALID.writeTo(exchange);
        }
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        String targetService = route != null && "lb".equals(route.getUri().getScheme())
                ? route.getUri().getHost() : null;
        if (targetService == null || targetService.isBlank()) {
            return GatewayError.SERVICE_ROUTING_UNAVAILABLE.writeTo(exchange);
        }
        return authenticateRequest.authenticate(token, targetService)
                .onErrorResume(InvalidAccessTokenException.class,
                        error -> tokenError(error).writeTo(exchange).then(Mono.empty()))
                .onErrorResume(AccessTokenVerificationUnavailableException.class,
                        error -> GatewayError.AUTH_SERVICE_UNAVAILABLE.writeTo(exchange).then(Mono.empty()))
                .flatMap(identity -> {
                    log.info("사용자 키 전달: 액세스 토큰 sub={} 를 X-Account-Id 와 서명한 X-Internal-Token 으로 바꿔 "
                                    + "{} {} 에 전달",
                            identity.accountId(), request.getMethod(), request.getURI().getPath());
                    return chain.filter(
                            withoutClientIdentity(exchange, identity.accountId(), identity.internalToken()));
                });
    }

    private Mono<Void> authenticateServiceRequest(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getRawPath();
        String scope;
        if (HttpMethod.POST.equals(request.getMethod()) && PROFILE_PATH.matcher(path).matches()) {
            scope = "profiles:create";
        } else if (HttpMethod.GET.equals(request.getMethod()) && PROFILE_PATH.matcher(path).matches()) {
            // A read without the Auth service key stays closed. The route is not required to reject it.
            var key = request.getHeaders().get(AUTH_SERVICE_KEY_HEADER);
            if (key == null || key.size() != 1 || key.get(0).isBlank()) {
                return GatewayError.INTERNAL_API_ACCESS_DENIED.writeTo(exchange);
            }
            scope = "profiles:create";
        } else if (HttpMethod.DELETE.equals(request.getMethod()) && PROFILE_PATH.matcher(path).matches()) {
            scope = "profiles:withdraw";
        } else if (HttpMethod.GET.equals(request.getMethod()) && NICKNAME_PATH.equals(path)) {
            scope = "nicknames:read";
        } else {
            return GatewayError.INTERNAL_API_ACCESS_DENIED.writeTo(exchange);
        }
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        if (route == null || !"lb".equals(route.getUri().getScheme())
                || !"member-service".equals(route.getUri().getHost())) {
            return GatewayError.SERVICE_ROUTING_UNAVAILABLE.writeTo(exchange);
        }
        var values = request.getHeaders().get(AUTH_SERVICE_KEY_HEADER);
        String key = values != null && values.size() == 1 ? values.get(0) : null;
        String internalToken;
        try {
            internalToken = authenticateAuthService.authenticate(key, scope);
        } catch (InvalidServiceCredentialException exception) {
            return GatewayError.SERVICE_ACCESS_DENIED.writeTo(exchange);
        } catch (ServiceAuthenticationUnavailableException exception) {
            return GatewayError.SERVICE_AUTH_UNAVAILABLE.writeTo(exchange);
        }
        ServerWebExchange forwarded = withoutClientIdentity(exchange, null, internalToken);
        // 서비스 요청에는 사용자 Access Token을 전달하지 않는다.
        ServerHttpRequest serviceRequest = forwarded.getRequest().mutate()
                .headers(headers -> headers.remove(HttpHeaders.AUTHORIZATION)).build();
        return chain.filter(forwarded.mutate().request(serviceRequest).build());
    }

    private static boolean isMemberInternalRequest(ServerHttpRequest request) {
        String decodedPath = request.getPath().pathWithinApplication().elements().stream()
                .map(element -> element instanceof PathContainer.PathSegment segment
                        ? segment.valueToMatch() : element.value())
                .collect(Collectors.joining());
        String normalizedPath = StringUtils.cleanPath("/" + String.join("/",
                StringUtils.tokenizeToStringArray(decodedPath, "/", false, true)));
        return internalPath(request.getURI().getRawPath()) || internalPath(normalizedPath);
    }

    private static boolean internalPath(String path) {
        return MEMBER_INTERNAL_PATH.equals(path) || path.startsWith(MEMBER_INTERNAL_PATH + "/");
    }

    private static boolean acceptsOptionalAccessToken(HttpMethod method, String path) {
        return HttpMethod.GET.equals(method)
                && (path.startsWith("/comment-service/api/")
                    || PUBLIC_POST_PATH.matcher(path).matches()
                    || PUBLIC_MEMBER_PATH.matcher(path).matches()
                    || "/media-service/api/media/attachments".equals(path)
                    || MEDIA_FILE_PATH.matcher(path).matches());
    }

    public static boolean requiresAccessToken(HttpMethod method, String path) {
        if (isPublicInfrastructure(path) || acceptsOptionalAccessToken(method, path)) {
            return false;
        }
        if (HttpMethod.GET.equals(method)
                && ("/.well-known/jwks.json".equals(path)
                        || "/board-service/api/boards".equals(path)
                        || "/board-service/api/categories".equals(path))) {
            return false;
        }
        if (HttpMethod.POST.equals(method)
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
                    headers.remove(AUTH_SERVICE_KEY_HEADER);
                    headers.remove(ACCOUNT_ID_HEADER);
                    headers.remove(INTERNAL_TOKEN_HEADER);
                    if (accountId != null) {
                        headers.set(ACCOUNT_ID_HEADER, accountId);
                    }
                    if (internalToken != null) {
                        headers.set(INTERNAL_TOKEN_HEADER, internalToken);
                    }
                })
                .build();
        return exchange.mutate().request(request).build();
    }

    private static GatewayError tokenError(InvalidAccessTokenException exception) {
        return switch (exception.reason()) {
            case EXPIRED -> GatewayError.ACCESS_TOKEN_EXPIRED;
            case REVOKED -> GatewayError.ACCESS_TOKEN_REVOKED;
            case INVALID -> GatewayError.ACCESS_TOKEN_INVALID;
            case SESSION_REPLACED -> GatewayError.SESSION_REPLACED;
            case SESSION_LOGGED_OUT -> GatewayError.SESSION_LOGGED_OUT;
            case SESSION_COMPROMISED -> GatewayError.SESSION_COMPROMISED;
            case SESSION_EXPIRED -> GatewayError.SESSION_EXPIRED;
            case SESSION_INVALID -> GatewayError.SESSION_INVALID;
        };
    }
}
