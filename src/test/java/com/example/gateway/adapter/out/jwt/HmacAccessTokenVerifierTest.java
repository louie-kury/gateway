package com.example.gateway.adapter.out.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import io.jsonwebtoken.Jwts;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.test.StepVerifier;

class HmacAccessTokenVerifierTest {

    private final SecretKey key = Jwts.SIG.HS256.key().build();
    private final HmacAccessTokenVerifier verifier = new HmacAccessTokenVerifier(key);

    @Test
    void acceptsTheExistingHmacContractWithoutIssuerAudienceOrIssuedAt() {
        StepVerifier.create(verifier.verify(token(null, key)))
                .assertNext(identity -> {
                    assertThat(identity.accountId()).isEqualTo("account-uuid");
                    assertThat(identity.tokenId()).isEqualTo("token-id");
                    assertThat(identity.loginId()).isEqualTo("user");
                })
                .verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sub", "loginId", "jti", "type", "exp", "expired", "blank-sub", "wrong-type"})
    void rejectsMissingInvalidOrExpiredClaims(String invalidClaim) {
        StepVerifier.create(verifier.verify(token(invalidClaim, key)))
                .expectError(InvalidAccessTokenException.class)
                .verify();
    }

    @Test
    void rejectsAnotherSigningKey() {
        StepVerifier.create(verifier.verify(token(null, Jwts.SIG.HS256.key().build())))
                .expectError(InvalidAccessTokenException.class)
                .verify();
    }

    @Test
    void rejectsMalformedTokens() {
        StepVerifier.create(verifier.verify("malformed"))
                .expectError(InvalidAccessTokenException.class)
                .verify();
    }

    private String token(String invalidClaim, SecretKey signingKey) {
        var builder = Jwts.builder();
        if (!"sub".equals(invalidClaim)) {
            builder.subject("blank-sub".equals(invalidClaim) ? " " : "account-uuid");
        }
        if (!"loginId".equals(invalidClaim)) {
            builder.claim("loginId", "user");
        }
        if (!"jti".equals(invalidClaim)) {
            builder.id("token-id");
        }
        if (!"type".equals(invalidClaim)) {
            builder.claim("type", "wrong-type".equals(invalidClaim) ? "refresh" : "access");
        }
        if (!"exp".equals(invalidClaim)) {
            builder.expiration(Date.from(Instant.now().plusSeconds("expired".equals(invalidClaim) ? -60 : 60)));
        }
        return builder.signWith(signingKey).compact();
    }
}
