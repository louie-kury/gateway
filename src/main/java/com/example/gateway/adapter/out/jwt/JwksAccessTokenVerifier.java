package com.example.gateway.adapter.out.jwt;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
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
            try {
                Claims claims = Jwts.parser().verifyWith(key)
                        .requireIssuer(issuer).requireAudience(audience)
                        .clock(() -> Date.from(clock.instant())).clockSkewSeconds(30)
                        .build().parseSignedClaims(token).getPayload();
                return validateClaims(token, claims);
            } catch (ExpiredJwtException exception) {
                // 만료 예외는 필수 클레임 검사보다 먼저 발생할 수 있어 서명 검증된 클레임도 다시 확인한다.
                validateClaims(token, exception.getClaims());
                throw new InvalidAccessTokenException(InvalidAccessTokenException.Reason.EXPIRED, exception);
            }
        } catch (JwtException | IllegalArgumentException | tools.jackson.core.JacksonException exception) {
            throw new InvalidAccessTokenException(exception);
        }
    }

    private AccessIdentity validateClaims(String token, Claims claims) {
        var payload = JSON.readTree(Decoders.BASE64URL.decode(token.split("\\.")[1]));
        if (!payload.path("sub").isString() || !payload.path("sid").isString() || !payload.path("iat").isNumber()
                || !payload.path("exp").isNumber()
                || !issuer.equals(claims.getIssuer()) || claims.getAudience() == null
                || !claims.getAudience().contains(audience)) {
            throw new InvalidAccessTokenException();
        }
        String accountId = claims.getSubject();
        String sessionId = claims.get("sid", String.class);
        Date issuedAt = claims.getIssuedAt();
        Date expiresAt = claims.getExpiration();
        Date notBefore = claims.getNotBefore();
        if (accountId == null || accountId.isBlank() || accountId.chars().anyMatch(Character::isISOControl)
                || sessionId == null || sessionId.isBlank() || sessionId.chars().anyMatch(Character::isISOControl)
                || issuedAt == null || expiresAt == null || !issuedAt.before(expiresAt)
                || issuedAt.toInstant().isAfter(clock.instant().plusSeconds(30))
                || (notBefore != null && notBefore.toInstant().isAfter(clock.instant().plusSeconds(30)))) {
            throw new InvalidAccessTokenException();
        }
        return new AccessIdentity(accountId, claims.getId(), sessionId);
    }
}
