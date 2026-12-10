package com.example.gateway.adapter.out.http;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException.Reason;
import com.example.gateway.application.port.out.CheckSessionPort;
import java.net.URI;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Auth 세션 상태 확인 API(POST /internal/auth/sessions/check) 호출. 계약: KJH-auth-service docs/api.md "세션 상태 확인 API".
public class AuthSessionCheckClient implements CheckSessionPort {

    static final String KEY_HEADER = "X-Auth-Internal-Key";
    // 연결·응답 처리를 포함한 전체 제한. 연결 제한(200ms)은 HttpClient에 설정한다. 재시도는 하지 않는다.
    static final Duration TIMEOUT = Duration.ofMillis(500);
    private static final Set<Reason> SESSION_REASONS = EnumSet.of(Reason.SESSION_REPLACED,
            Reason.SESSION_LOGGED_OUT, Reason.SESSION_COMPROMISED, Reason.SESSION_EXPIRED, Reason.SESSION_INVALID);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Logger log = LoggerFactory.getLogger(AuthSessionCheckClient.class);

    private final WebClient client;
    private final URI uri;
    private final String key;

    public AuthSessionCheckClient(WebClient client, URI uri, String key) {
        this.client = client;
        this.uri = uri;
        this.key = key;
    }

    @Override
    public Mono<Void> check(String accountId, String sessionId) {
        if (key == null || key.isBlank()) {
            log.warn("Auth 세션 확인 비밀값이 설정되지 않아 보호 요청을 503으로 거부합니다.");
            return Mono.error(new AccessTokenVerificationUnavailableException());
        }
        return client.post().uri(uri)
                .header(KEY_HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("accountId", accountId, "sessionId", sessionId))
                .exchangeToMono(response -> response.statusCode().value() == 200
                        ? response.bodyToMono(String.class).defaultIfEmpty("")
                        : response.releaseBody().then(Mono.error(new IllegalStateException(
                                "Auth 세션 확인 응답 상태 " + response.statusCode().value()))))
                .timeout(TIMEOUT)
                .flatMap(AuthSessionCheckClient::interpret)
                // 비활성 판정 외의 모든 실패는 사용자 인증 실패가 아니라 확인 불가(503)로 처리한다.
                .onErrorMap(error -> !(error instanceof InvalidAccessTokenException), error -> {
                    log.warn("Auth 세션 상태 확인 실패 ({}: {})", error.getClass().getSimpleName(), error.getMessage());
                    return new AccessTokenVerificationUnavailableException(error);
                });
    }

    private static Mono<Void> interpret(String body) {
        JsonNode data = JSON.readTree(body).path("data");
        JsonNode active = data.path("active");
        if (!active.isBoolean()) {
            return Mono.error(new IllegalStateException("Auth 세션 확인 응답에 data.active 가 없습니다."));
        }
        if (active.booleanValue()) {
            return Mono.empty();
        }
        return Mono.error(new InvalidAccessTokenException(reason(data.path("reason"))));
    }

    // 모르는 사유는 Gateway 오류 코드로 그대로 노출하지 않고 SESSION_INVALID로 처리한다.
    private static Reason reason(JsonNode reason) {
        if (reason.isString()) {
            for (Reason candidate : SESSION_REASONS) {
                if (candidate.name().equals(reason.asString())) {
                    return candidate;
                }
            }
        }
        return Reason.SESSION_INVALID;
    }
}
