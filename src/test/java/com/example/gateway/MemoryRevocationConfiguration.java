package com.example.gateway;

import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Mono;

@TestConfiguration
public class MemoryRevocationConfiguration {

    @Bean
    RevokedAccessTokenLookup revokedAccessTokenLookup() {
        return tokenId -> Mono.just(false);
    }
}
