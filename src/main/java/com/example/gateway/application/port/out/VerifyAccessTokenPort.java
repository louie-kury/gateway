package com.example.gateway.application.port.out;

import com.example.gateway.application.domain.model.AccessIdentity;
import reactor.core.publisher.Mono;

public interface VerifyAccessTokenPort {

    // 신원 하나를 반환하며, 잘못된 토큰과 키 확인 장애를 각각 도메인 예외로 구분한다. 빈 Mono는 반환하지 않는다.
    Mono<AccessIdentity> verify(String token);
}
