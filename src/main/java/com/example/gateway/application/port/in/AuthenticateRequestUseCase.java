package com.example.gateway.application.port.in;

import com.example.gateway.application.domain.model.ForwardedIdentity;
import reactor.core.publisher.Mono;

public interface AuthenticateRequestUseCase {

    Mono<ForwardedIdentity> authenticate(String token);
}
