package com.example.gateway.application.port.in;

import com.example.gateway.application.domain.model.ForwardedIdentity;
import reactor.core.publisher.Mono;

public interface AuthenticateRequestUseCase {

    // targetService는 Gateway가 선택한 라우트의 서비스명이며 외부 요청 헤더를 사용하지 않는다.
    Mono<ForwardedIdentity> authenticate(String token, String targetService);
}
