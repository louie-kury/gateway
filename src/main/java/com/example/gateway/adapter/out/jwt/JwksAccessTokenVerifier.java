package com.example.gateway.adapter.out.jwt;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.Date;
import reactor.core.publisher.Mono;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

public class JwksAccessTokenVerifier implements VerifyAccessTokenPort {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final JwksPublicKeyProvider keys;
    private final String issuer;
    private final String audience;
    private final Clock clock;

    public JwksAccessTokenVerifier(JwksPublicKeyProvider keys, String issuer, String audience, Clock clock) {
        this.keys = keys;
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
    }

    @Override
    public Mono<AccessIdentity> verify(String token) {
        return Mono.fromCallable(() -> keyId(token))
                .flatMap(kid -> keys.find(kid).map(key -> verifyClaims(token, key)));
    }

    private String keyId(String token) {
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3 || parts[1].isEmpty() || parts[2].isEmpty()) {
                throw new InvalidAccessTokenException();
            }
            var header = JSON.readTree(Decoders.BASE64URL.decode(parts[0]));
            var kid = header.get("kid");
            if (!"RS256".equals(header.path("alg").asString()) || header.has("zip")
                    || kid == null || !kid.isString() || kid.asString().isBlank()) {
                throw new InvalidAccessTokenException();
            }
            return kid.asString();
        } catch (JwtException | IllegalArgumentException | tools.jackson.core.JacksonException exception) {
            throw new InvalidAccessTokenException(exception);
        }
    }

    private AccessIdentity verifyClaims(String token, RSAPublicKey key) {
        try {
            Claims claims = Jwts.parser().verifyWith(key)
                    .requireIssuer(issuer).requireAudience(audience)
                    .clock(() -> Date.from(clock.instant())).clockSkewSeconds(30)
                    .build().parseSignedClaims(token).getPayload();
            var payload = JSON.readTree(Decoders.BASE64URL.decode(token.split("\\.")[1]));
            if (!payload.path("sub").isString() || !payload.path("iat").isNumber()
                    || !payload.path("exp").isNumber()) {
                throw new InvalidAccessTokenException();
            }
            String accountId = claims.getSubject();
            Date issuedAt = claims.getIssuedAt();
            Date expiresAt = claims.getExpiration();
            if (accountId == null || accountId.isBlank() || accountId.chars().anyMatch(Character::isISOControl)
                    || issuedAt == null || expiresAt == null || !issuedAt.before(expiresAt)
                    || issuedAt.toInstant().isAfter(clock.instant().plusSeconds(30))) {
                throw new InvalidAccessTokenException();
            }
            return new AccessIdentity(accountId, claims.getId());
        } catch (JwtException | IllegalArgumentException | tools.jackson.core.JacksonException exception) {
            throw new InvalidAccessTokenException(exception);
        }
    }
}
