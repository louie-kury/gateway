package com.example.gateway.adapter.out.jwt;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import javax.crypto.SecretKey;
import reactor.core.publisher.Mono;

public class HmacAccessTokenVerifier implements VerifyAccessTokenPort {

    private final SecretKey accessKey;

    public HmacAccessTokenVerifier(SecretKey accessKey) {
        this.accessKey = accessKey;
    }

    @Override
    public Mono<AccessIdentity> verify(String token) {
        return Mono.fromCallable(() -> parseAccessToken(token));
    }

    private AccessIdentity parseAccessToken(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(accessKey).build().parseSignedClaims(token).getPayload();
            String accountId = claims.getSubject();
            String loginId = claims.get("loginId", String.class);
            String type = claims.get("type", String.class);
            String tokenId = claims.getId();
            if (!"access".equals(type) || isBlank(accountId) || isBlank(loginId)
                    || isBlank(tokenId) || claims.getExpiration() == null) {
                throw new InvalidAccessTokenException();
            }
            return new AccessIdentity(accountId, tokenId, loginId);
        } catch (JwtException | IllegalArgumentException exception) {
            throw new InvalidAccessTokenException(exception);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
