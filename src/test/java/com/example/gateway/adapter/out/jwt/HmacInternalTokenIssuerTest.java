package com.example.gateway.adapter.out.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.jsonwebtoken.Jwts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class HmacInternalTokenIssuerTest {

    @Test
    void preservesTheInternalClaimsLifetimeAndDistinctTokenIds() {
        var key = Jwts.SIG.HS256.key().build();
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var issuer = new HmacInternalTokenIssuer(
                key, Duration.ofSeconds(60), Clock.fixed(now, ZoneOffset.UTC));
        var parser = Jwts.parser().verifyWith(key).requireIssuer("gateway").requireAudience("media-service").build();
        var first = parser.parseSignedClaims(issuer.issueInternalToken("account-uuid", "media-service")).getPayload();
        var second = parser.parseSignedClaims(issuer.issueInternalToken("account-uuid", "media-service")).getPayload();

        assertThat(first.getIssuer()).isEqualTo("gateway");
        assertThat(first.getAudience()).containsExactly("media-service");
        assertThat(first.getSubject()).isEqualTo("account-uuid");
        assertThat(first.get("accountId", String.class)).isEqualTo("account-uuid");
        assertThat(first.getIssuedAt().toInstant()).isEqualTo(now);
        assertThat(first.getExpiration().toInstant()).isEqualTo(now.plusSeconds(60));
        assertThat(first.getId()).isNotBlank().isNotEqualTo(second.getId());
    }

    @Test
    void mediaTokenIsRejectedByAConsumerExpectingAnotherService() {
        var key = Jwts.SIG.HS256.key().build();
        var issuer = new HmacInternalTokenIssuer(key, Duration.ofSeconds(60), Clock.systemUTC());
        var token = issuer.issueInternalToken("account-uuid", "media-service");
        var boardVerifier = Jwts.parser().verifyWith(key)
                .requireIssuer("gateway").requireAudience("board-service").build();

        assertThatThrownBy(() -> boardVerifier.parseSignedClaims(token))
                .isInstanceOf(io.jsonwebtoken.IncorrectClaimException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsMissingAudience(String targetService) {
        var issuer = new HmacInternalTokenIssuer(
                Jwts.SIG.HS256.key().build(), Duration.ofSeconds(60), Clock.systemUTC());
        assertThatIllegalArgumentException().isThrownBy(() -> issuer.issueInternalToken("account", targetService));
    }
    @ParameterizedTest
    @ValueSource(ints = {32, 48, 64})
    void serviceTokensPreserveHmacKeyCompatibilityAndFixedLifetime(int keyBytes) {
        byte[] bytes = new byte[keyBytes];
        new java.security.SecureRandom().nextBytes(bytes);
        var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(bytes);
        var issuer = new HmacInternalTokenIssuer(key, Duration.ofMinutes(5), Clock.systemUTC());
        var first = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(issuer.issueAuthServiceToken("profiles:create"));
        var second = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(issuer.issueAuthServiceToken("nicknames:read"));
        assertThat(first.getHeader().getAlgorithm()).isEqualTo(switch (keyBytes) {
            case 32 -> "HS256";
            case 48 -> "HS384";
            default -> "HS512";
        });
        assertThat(first.getPayload().getId()).isNotEqualTo(second.getPayload().getId());
        assertThat(Duration.between(first.getPayload().getIssuedAt().toInstant(),
                first.getPayload().getExpiration().toInstant())).isEqualTo(Duration.ofSeconds(60));
        assertThat(first.getPayload().get("scope")).isEqualTo("profiles:create");
        assertThat(second.getPayload().get("scope")).isEqualTo("nicknames:read");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"profiles:delete", "profiles:create nicknames:read"})
    void cannotIssueUnapprovedServiceScopes(String scope) {
        var issuer = new HmacInternalTokenIssuer(
                Jwts.SIG.HS256.key().build(), Duration.ofSeconds(60), Clock.systemUTC());
        assertThatIllegalArgumentException().isThrownBy(() -> issuer.issueAuthServiceToken(scope));
    }

}
