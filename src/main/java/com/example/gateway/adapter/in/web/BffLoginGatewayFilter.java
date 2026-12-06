package com.example.gateway.adapter.in.web;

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
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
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
    private static final String LOGIN_PATH = "/auth-service/api/auth/login";
    private final byte[] expectedKey;
    private final Set<InetAddress> allowedPeers;
    private final LoginMode loginMode;

    public BffLoginGatewayFilter(String key, List<String> allowedPeers) {
        this(key, allowedPeers, LoginMode.BFF);
    }

    public BffLoginGatewayFilter(String key, List<String> allowedPeers, LoginMode loginMode) {
        this.loginMode = java.util.Objects.requireNonNull(loginMode);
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
        String clientIp = null;
        if (login) {
            // 후속 서버의 경로 정규화로 우회하지 못하게 하며, 허용할 때는 원본 경로가 정확히 같아야 한다.
            if (!LOGIN_PATH.equals(request.getURI().getRawPath())) {
                return reject(exchange, HttpStatus.FORBIDDEN);
            }
            if (loginMode == LoginMode.BFF && (expectedKey.length == 0 || allowedPeers.isEmpty())) {
                return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE);
            }
            var peer = request.getRemoteAddress();
            if (peer == null || peer.isUnresolved()) {
                return reject(exchange, HttpStatus.FORBIDDEN);
            }
            if (loginMode == LoginMode.DIRECT) {
                clientIp = peer.getAddress().getHostAddress();
            } else {
                String key = singleHeader(request, BFF_KEY_HEADER);
                clientIp = singleHeader(request, CLIENT_IP_HEADER);
                if (!allowedPeers.contains(peer.getAddress()) || key == null
                        || !MessageDigest.isEqual(expectedKey, key.getBytes(StandardCharsets.UTF_8))) {
                    return reject(exchange, HttpStatus.FORBIDDEN);
                }
            }
            if (ipLiteral(clientIp) == null) {
                return reject(exchange, HttpStatus.FORBIDDEN);
            }
        }
        String forwardedClientIp = clientIp;
        ServerHttpRequest forwarded = request.mutate().headers(headers -> {
            headers.remove(BFF_KEY_HEADER);
            if (login) {
                headers.set(CLIENT_IP_HEADER, forwardedClientIp);
            }
        }).build();
        return chain.filter(exchange.mutate().request(forwarded).build());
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

    private static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }
}
