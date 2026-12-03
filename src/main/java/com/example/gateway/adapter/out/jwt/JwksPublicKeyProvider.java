package com.example.gateway.adapter.out.jwt;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import io.jsonwebtoken.security.Jwks;
import io.jsonwebtoken.security.RsaPublicJwk;
import java.net.URI;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

public class JwksPublicKeyProvider {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private final WebClient client;
    private final URI uri;
    private final Clock clock;
    private Map<String, RSAPublicKey> cachedKeys = Map.of();
    private Instant expiresAt = Instant.MIN;
    private Instant lastAttempt;
    private Mono<Map<String, RSAPublicKey>> inFlight;

    public JwksPublicKeyProvider(WebClient client, URI uri, Clock clock) {
        this.client = client;
        this.uri = uri;
        this.clock = clock;
    }

    public Mono<RSAPublicKey> find(String kid) {
        return Mono.defer(() -> lookup(kid));
    }

    private synchronized Mono<RSAPublicKey> lookup(String kid) {
        Instant now = clock.instant();
        if (now.isBefore(expiresAt) && cachedKeys.containsKey(kid)) {
            return Mono.just(cachedKeys.get(kid));
        }
        if (inFlight != null) {
            return inFlight.flatMap(keys -> select(keys, kid));
        }
        if (lastAttempt != null && now.isBefore(lastAttempt.plusSeconds(30))) {
            return Mono.error(new AccessTokenVerificationUnavailableException());
        }
        lastAttempt = now;
        inFlight = client.get().uri(uri).retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> Mono.just(new AccessTokenVerificationUnavailableException()))
                .bodyToMono(String.class)
                .switchIfEmpty(Mono.error(new AccessTokenVerificationUnavailableException()))
                .map(this::parseKeys)
                .timeout(Duration.ofSeconds(2))
                .onErrorMap(error -> new AccessTokenVerificationUnavailableException(error))
                .doOnNext(this::cacheKeys)
                .doFinally(signal -> clearInFlight())
                .cache();
        return inFlight.flatMap(keys -> select(keys, kid));
    }

    private Mono<RSAPublicKey> select(Map<String, RSAPublicKey> keys, String kid) {
        RSAPublicKey key = keys.get(kid);
        return key == null ? Mono.error(new InvalidAccessTokenException()) : Mono.just(key);
    }

    private Map<String, RSAPublicKey> parseKeys(String body) {
        var keys = JSON.readTree(body).path("keys");
        if (!keys.isArray()) {
            throw new IllegalArgumentException("JWKS keys 배열이 필요합니다.");
        }
        if (keys.isEmpty()) {
            return Map.of();
        }
        var result = new HashMap<String, RSAPublicKey>();
        for (var jwk : Jwks.setParser().ignoreUnsupported(false).build().parse(body)) {
            if (!(jwk instanceof RsaPublicJwk rsa) || jwk.getId() == null || jwk.getId().isBlank()
                    || (jwk.getAlgorithm() != null && !"RS256".equals(jwk.getAlgorithm()))
                    || (jwk.get("use") != null && !"sig".equals(jwk.get("use")))) {
                continue;
            }
            if (jwk.get("key_ops") instanceof java.util.Collection<?> operations
                    && !operations.contains("verify")) {
                continue;
            }
            RSAPublicKey key = rsa.toKey();
            if (key.getModulus().bitLength() < 2048 || result.putIfAbsent(jwk.getId(), key) != null) {
                throw new IllegalArgumentException("JWKS RSA 키를 사용할 수 없습니다.");
            }
        }
        return Map.copyOf(result);
    }

    private synchronized void cacheKeys(Map<String, RSAPublicKey> keys) {
        cachedKeys = keys;
        expiresAt = clock.instant().plus(Duration.ofMinutes(5));
    }

    private synchronized void clearInFlight() {
        inFlight = null;
    }
}
