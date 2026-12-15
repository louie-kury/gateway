package com.example.gateway.adapter.in.web;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import io.netty.util.NetUtil;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public class BffLoginGatewayFilter implements GlobalFilter, Ordered {

    public enum LoginMode {
        BFF, DIRECT
    }

    public static final String BFF_KEY_HEADER = "X-BFF-Internal-Key";
    public static final String CLIENT_IP_HEADER = "X-Client-IP";
    public static final String AUTH_INTERNAL_KEY_HEADER = "X-Auth-Internal-Key";
    private static final String LOGIN_PATH = "/auth-service/api/auth/login";
    private static final String LOGOUT_PATH = "/auth-service/api/auth/logout";
    private static final String REFRESH_PATH = "/auth-service/api/auth/refresh";
    private static final Set<String> BFF_SESSION_PATHS = Set.of(
            "/auth-service/api/auth/bff-sessions",
            "/auth-service/api/auth/bff-sessions/read",
            "/auth-service/api/auth/bff-sessions/delete");
    private static final String AUTH_SERVICE = "auth-service";
    private final byte[] expectedKey;
    private final Set<InetAddress> allowedPeers;
    private final LoginMode loginMode;
    private final String authInternalKey;

    public BffLoginGatewayFilter(String key, List<String> allowedPeers) {
        this(key, allowedPeers, LoginMode.BFF);
    }

    public BffLoginGatewayFilter(String key, List<String> allowedPeers, LoginMode loginMode) {
        this(key, allowedPeers, loginMode, null);
    }

    public BffLoginGatewayFilter(String key, List<String> allowedPeers, LoginMode loginMode,
            String authInternalKey) {
        this.loginMode = java.util.Objects.requireNonNull(loginMode);
        this.authInternalKey = authInternalKey == null || authInternalKey.isBlank() ? null : authInternalKey;
        this.expectedKey = key == null || key.isBlank() ? new byte[0] : key.getBytes(StandardCharsets.UTF_8);
        var addresses = new HashSet<InetAddress>();
        for (String peer : allowedPeers) {
            InetAddress address = ipLiteral(peer);
            if (address == null) {
                throw new IllegalStateException("BFF 허용 피어는 정확한 IPv4·IPv6 주소여야 합니다.");
            }
            addresses.add(address);
        }
        this.allowedPeers = Set.copyOf(addresses);
    }

    @Override
    public int getOrder() {
        return -110;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String decodedPath = request.getPath().pathWithinApplication().elements().stream()
                .map(element -> element instanceof PathContainer.PathSegment segment
                        ? segment.valueToMatch() : element.value())
                .collect(Collectors.joining());
        String normalizedPath = StringUtils.cleanPath("/" + String.join("/",
                StringUtils.tokenizeToStringArray(decodedPath, "/", false, true)));
        boolean login = HttpMethod.POST.equals(request.getMethod())
                && LOGIN_PATH.equals(normalizedPath);
        boolean bffSession = HttpMethod.POST.equals(request.getMethod())
                && BFF_SESSION_PATHS.contains(normalizedPath);
        boolean logout = HttpMethod.POST.equals(request.getMethod())
                && LOGOUT_PATH.equals(normalizedPath);
        boolean refresh = HttpMethod.POST.equals(request.getMethod())
                && REFRESH_PATH.equals(normalizedPath);
        if (bffSession || logout || refresh) {
            // 세션 API는 로그인 모드와 관계없이 BFF 서버 자격을 요구한다.
            if (!normalizedPath.equals(request.getURI().getRawPath())) {
                return GatewayError.SERVICE_ACCESS_DENIED.writeTo(exchange);
            }
            if (expectedKey.length == 0 || allowedPeers.isEmpty() || (bffSession && authInternalKey == null)) {
                return GatewayError.SERVICE_AUTH_UNAVAILABLE.writeTo(exchange);
            }
            if (!isBffServer(request)) {
                return GatewayError.SERVICE_ACCESS_DENIED.writeTo(exchange);
            }
            Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
            if (route == null || !"lb".equals(route.getUri().getScheme())
                    || !AUTH_SERVICE.equals(route.getUri().getHost())) {
                return GatewayError.SERVICE_ROUTING_UNAVAILABLE.writeTo(exchange);
            }
        }
        String clientIp = null;
        if (login) {
            // 후속 서버의 경로 정규화로 우회하지 못하게 하며, 허용할 때는 원본 경로가 정확히 같아야 한다.
            if (!LOGIN_PATH.equals(request.getURI().getRawPath())) {
                return GatewayError.LOGIN_REQUEST_NOT_ALLOWED.writeTo(exchange);
            }
            if (loginMode == LoginMode.BFF && (expectedKey.length == 0 || allowedPeers.isEmpty())) {
                return GatewayError.SERVICE_AUTH_UNAVAILABLE.writeTo(exchange);
            }
            var peer = request.getRemoteAddress();
            if (peer == null || peer.isUnresolved()) {
                return GatewayError.LOGIN_REQUEST_NOT_ALLOWED.writeTo(exchange);
            }
            if (loginMode == LoginMode.DIRECT) {
                clientIp = peer.getAddress().getHostAddress();
            } else {
                clientIp = singleHeader(request, CLIENT_IP_HEADER);
                if (!isBffServer(request)) {
                    return GatewayError.BFF_ACCESS_DENIED.writeTo(exchange);
                }
            }
            if (ipLiteral(clientIp) == null) {
                return GatewayError.BFF_ACCESS_DENIED.writeTo(exchange);
            }
        }
        String forwardedClientIp = clientIp;
        ServerHttpRequest forwarded = request.mutate().headers(headers -> {
            headers.remove(BFF_KEY_HEADER);
            // 외부에서 넣은 Auth 내부 키는 버리고, 인증한 세션 요청에만 Gateway 값을 붙인다.
            headers.remove(AUTH_INTERNAL_KEY_HEADER);
            if (logout || refresh) {
                headers.remove(HttpHeaders.AUTHORIZATION);
                headers.remove(CLIENT_IP_HEADER);
            }
            if (login) {
                headers.set(CLIENT_IP_HEADER, forwardedClientIp);
            }
            if (bffSession) {
                headers.set(AUTH_INTERNAL_KEY_HEADER, authInternalKey);
            }
        }).build();
        return chain.filter(exchange.mutate().request(forwarded).build());
    }

    private boolean isBffServer(ServerHttpRequest request) {
        var peer = request.getRemoteAddress();
        String key = singleHeader(request, BFF_KEY_HEADER);
        return peer != null && !peer.isUnresolved() && allowedPeers.contains(peer.getAddress()) && key != null
                && MessageDigest.isEqual(expectedKey, key.getBytes(StandardCharsets.UTF_8));
    }

    private static String singleHeader(ServerHttpRequest request, String name) {
        var values = request.getHeaders().get(name);
        return values != null && values.size() == 1 ? values.get(0) : null;
    }

    private static InetAddress ipLiteral(String value) {
        if (value == null || value.isEmpty() || value.chars().anyMatch(Character::isWhitespace)
                || value.indexOf('%') >= 0 || value.indexOf('[') >= 0 || value.indexOf(']') >= 0) {
            return null;
        }
        byte[] address = NetUtil.createByteArrayFromIpAddressString(value);
        if (address == null) {
            return null;
        }
        try {
            return InetAddress.getByAddress(address);
        } catch (UnknownHostException exception) {
            throw new IllegalStateException("IP 주소 변환에 실패했습니다.", exception);
        }
    }

}
