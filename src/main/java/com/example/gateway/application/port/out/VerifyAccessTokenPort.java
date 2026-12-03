package com.example.gateway.application.port.out;

import com.example.gateway.application.domain.model.AccessIdentity;
import reactor.core.publisher.Mono;

public interface VerifyAccessTokenPort {

    Mono<AccessIdentity> verify(String token);
}
