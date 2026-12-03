package com.example.gateway.application.port.out;

import reactor.core.publisher.Mono;

public interface RevokedAccessTokenLookup {

    // 필터가 저장소 구현을 몰라도 폐기 여부를 비동기로 받을 수 있다. true는 해당 토큰이 폐기됐다는 뜻이다.
    Mono<Boolean> isRevoked(String tokenId);
}
