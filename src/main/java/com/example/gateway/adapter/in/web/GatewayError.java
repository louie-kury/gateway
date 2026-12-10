package com.example.gateway.adapter.in.web;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public enum GatewayError {
    LOGIN_REQUIRED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
    ACCESS_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "로그인이 만료되었습니다. 다시 로그인해 주세요."),
    ACCESS_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요."),
    ACCESS_TOKEN_REVOKED(HttpStatus.UNAUTHORIZED, "종료된 로그인입니다. 다시 로그인해 주세요."),
    SESSION_REPLACED(HttpStatus.UNAUTHORIZED, "다른 곳에서 새로 로그인해 현재 로그인이 종료되었습니다."),
    SESSION_LOGGED_OUT(HttpStatus.UNAUTHORIZED, "로그아웃된 로그인입니다. 다시 로그인해 주세요."),
    SESSION_COMPROMISED(HttpStatus.UNAUTHORIZED, "보안을 위해 로그인이 종료되었습니다. 다시 로그인해 주세요."),
    SESSION_EXPIRED(HttpStatus.UNAUTHORIZED, "로그인 유지 기간이 끝났습니다. 다시 로그인해 주세요."),
    SESSION_INVALID(HttpStatus.UNAUTHORIZED, "로그인 상태를 확인할 수 없습니다. 다시 로그인해 주세요."),
    LOGIN_REQUEST_NOT_ALLOWED(HttpStatus.FORBIDDEN, "허용된 로그인 경로와 요청 환경을 확인해 주세요."),
    BFF_ACCESS_DENIED(HttpStatus.FORBIDDEN, "허용된 로그인 요청이 아닙니다. 서비스 관리자에게 문의해 주세요."),
    SERVICE_ACCESS_DENIED(HttpStatus.FORBIDDEN, "서비스 간 인증에 실패했습니다. 연동 설정을 확인해 주세요."),
    INTERNAL_API_ACCESS_DENIED(HttpStatus.FORBIDDEN, "이 경로 또는 요청 방식으로는 내부 API에 접근할 수 없습니다."),
    SERVICE_AUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE,
            "서비스 인증 설정이 준비되지 않아 요청을 처리할 수 없습니다."),
    AUTH_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE,
            "로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    SERVICE_ROUTING_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE,
            "요청을 처리할 서비스 정보를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    API_DOCS_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 서비스의 API 문서를 찾을 수 없습니다."),
    API_DOCS_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "API 문서 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    API_DOCS_BAD_GATEWAY(HttpStatus.BAD_GATEWAY, "API 문서 서비스에서 정상적인 응답을 받지 못했습니다."),
    API_DOCS_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "API 문서 조회 시간이 초과되었습니다. 잠시 후 다시 시도해 주세요.");

    private final HttpStatus status;
    private final byte[] body;

    GatewayError(HttpStatus status, String message) {
        this.status = status;
        this.body = ("{\"code\":\"" + name() + "\",\"message\":\"" + message + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }

    public Mono<Void> writeTo(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    public ResponseEntity<String> response() {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(new String(body, StandardCharsets.UTF_8));
    }
}
