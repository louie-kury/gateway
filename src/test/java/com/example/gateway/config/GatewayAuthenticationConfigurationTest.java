package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GatewayAuthenticationConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "uri", "file", "credentials", "fragment"})
    void rejectsInvalidJwksConfiguration(String problem) {
        var properties = properties();
        switch (problem) {
            case "issuer" -> properties.setIssuer(" ");
            case "audience" -> properties.setAudience(null);
            case "uri" -> properties.setJwksUri(null);
            case "file" -> properties.setJwksUri(java.net.URI.create("file:///tmp/keys"));
            case "credentials" -> properties.setJwksUri(java.net.URI.create("http://user@localhost/keys"));
            case "fragment" -> properties.setJwksUri(java.net.URI.create("http://localhost/keys#fragment"));
            default -> throw new AssertionError(problem);
        }

        assertThatIllegalStateException().isThrownBy(() -> new GatewayAuthenticationConfiguration(properties));
    }

    @Test
    void rejectsShortInternalKeys() {
        var properties = properties();
        properties.setInternalTokenSecret("short");

        assertThatIllegalStateException().isThrownBy(() -> new GatewayAuthenticationConfiguration(properties));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 301})
    void rejectsInvalidInternalLifetimes(long seconds) {
        var properties = properties();
        properties.setInternalTokenTtl(Duration.ofSeconds(seconds));

        assertThatIllegalStateException().isThrownBy(() -> new GatewayAuthenticationConfiguration(properties));
    }

    @Test
    void nullLifetimeKeepsTheSixtySecondDefault() {
        var properties = properties();
        properties.setInternalTokenTtl(null);
        var issuer = new GatewayAuthenticationConfiguration(properties).internalTokenIssuer();
        var key = Keys.hmacShaKeyFor(
                properties.getInternalTokenSecret().getBytes(StandardCharsets.UTF_8));
        var claims = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(issuer.issueInternalToken("account", "media-service")).getPayload();

        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofSeconds(60));
    }

    private GatewayAuthProperties properties() {
        var properties = new GatewayAuthProperties();
        properties.setIssuer("issuer");
        properties.setAudience("gateway");
        properties.setJwksUri(java.net.URI.create("http://localhost/jwks"));
        properties.setInternalTokenSecret(
                Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded()));
        return properties;
    }
}
