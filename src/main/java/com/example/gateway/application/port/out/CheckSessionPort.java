package com.example.gateway.application.port.out;

import reactor.core.publisher.Mono;

public interface CheckSessionPort {

    // 활성 세션이면 값 없이 완료한다. 비활성 세션은 InvalidAccessTokenException(세션 사유),
    // 상태를 확인할 수 없으면 AccessTokenVerificationUnavailableException으로 실패한다.
    Mono<Void> check(String accountId, String sessionId);
}
