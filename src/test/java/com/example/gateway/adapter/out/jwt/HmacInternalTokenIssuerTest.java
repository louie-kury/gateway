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
}
