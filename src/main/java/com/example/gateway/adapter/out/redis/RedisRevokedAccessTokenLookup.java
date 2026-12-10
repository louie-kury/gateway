package com.example.gateway.adapter.out.redis;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// gateway.auth.revocation이 redis이거나 생략되면 이 구현을 등록한다.
@Component
@ConditionalOnProperty(prefix = "gateway.auth", name = "revocation", havingValue = "redis", matchIfMissing = true)
public class RedisRevokedAccessTokenLookup implements RevokedAccessTokenLookup {

    static final String KEY_PREFIX = "auth:revoked:";

    private final ReactiveStringRedisTemplate redis;

    public RedisRevokedAccessTokenLookup(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Mono<Boolean> isRevoked(String tokenId) {
        // 액세스 토큰의 jti로 폐기 키를 찾는다. 키가 존재하면 토큰 자체의 만료 시각이 남아 있어도 요청을 거부한다.
        // 예를 들어 jti가 token-42라면 auth:revoked:token-42의 존재 여부만 조회한다. Redis 연결 오류는 false와 구분되어 필터에 오류로 전달된다.
        return redis.hasKey(KEY_PREFIX + tokenId)
                .onErrorMap(error -> error instanceof RedisConnectionFailureException
                                || error instanceof QueryTimeoutException,
                        AccessTokenVerificationUnavailableException::new);
    }
}
