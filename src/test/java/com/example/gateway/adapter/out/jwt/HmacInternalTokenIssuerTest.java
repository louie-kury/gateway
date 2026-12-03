package com.example.gateway.adapter.out.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import io.jsonwebtoken.Jwts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class HmacInternalTokenIssuerTest {

    @Test
    void preservesTheInternalClaimsLifetimeAndDistinctTokenIds() {
        var key = Jwts.SIG.HS256.key().build();
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var issuer = new HmacInternalTokenIssuer(
                key, Duration.ofSeconds(60), Clock.fixed(now, ZoneOffset.UTC));
        var parser = Jwts.parser().verifyWith(key).build();
        var first = parser.parseSignedClaims(issuer.issueInternalToken("account-uuid")).getPayload();
        var second = parser.parseSignedClaims(issuer.issueInternalToken("account-uuid")).getPayload();

        assertThat(first.getSubject()).isEqualTo("account-uuid");
        assertThat(first.get("accountId", String.class)).isEqualTo("account-uuid");
        assertThat(first.getIssuedAt().toInstant()).isEqualTo(now);
        assertThat(first.getExpiration().toInstant()).isEqualTo(now.plusSeconds(60));
        assertThat(first.getId()).isNotBlank().isNotEqualTo(second.getId());
    }
}
