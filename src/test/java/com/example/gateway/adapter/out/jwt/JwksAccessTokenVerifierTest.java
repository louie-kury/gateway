package com.example.gateway.adapter.out.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Jwks;
import java.net.URI;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class JwksAccessTokenVerifierTest {

    private static final KeyPair KEY = Jwts.SIG.RS256.keyPair().build();
    private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JwksAccessTokenVerifier verifier = new JwksAccessTokenVerifier(
            new JwksPublicKeyProvider(WebClient.builder().exchangeFunction(request -> {
                assertThat(request.url()).isEqualTo(URI.create("http://localhost/jwks"));
                return Mono.just(ClientResponse.create(HttpStatus.OK).body(jwks(KEY, "key-1")).build());
            }).build(),
                    URI.create("http://localhost/jwks"), clock), "issuer", "gateway", clock);

    @Test
    void acceptsAuthContractWithoutLegacyClaims() {
        StepVerifier.create(verifier.verify(token().compact()))
                .assertNext(identity -> {
                    assertThat(identity.accountId()).isEqualTo("account-uuid");
                    assertThat(identity.tokenId()).isNull();
                }).verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "missing-issuer", "audience", "missing-audience", "sub",
            "blank-sub", "header-sub", "iat", "exp", "future-iat",
            "time-order", "kid", "blank-kid", "unknown-kid", "wrong-signature", "rs512"})
    void rejectsInvalidTokens(String problem) {
        var builder = token();
        switch (problem) {
            case "issuer" -> builder.issuer("other");
            case "missing-issuer" -> builder.issuer(null);
            case "audience" -> builder.audience().clear().add("other").and();
            case "missing-audience" -> builder.audience().clear().and();
            case "sub" -> builder.subject(null);
            case "blank-sub" -> builder.subject(" ");
            case "header-sub" -> builder.subject("account\r\nforged");
            case "iat" -> builder.issuedAt(null);
            case "exp" -> builder.expiration(null);
            case "future-iat" -> builder.issuedAt(Date.from(NOW.plusSeconds(31)));
            case "time-order" -> builder.issuedAt(Date.from(NOW)).expiration(Date.from(NOW));
            case "kid" -> builder.header().keyId(null).and();
            case "blank-kid" -> builder.header().keyId(" ").and();
            case "unknown-kid" -> builder.header().keyId("other").and();
            case "wrong-signature" -> builder.signWith(Jwts.SIG.RS256.keyPair().build().getPrivate(), Jwts.SIG.RS256);
            case "rs512" -> builder.signWith(Jwts.SIG.RS512.keyPair().build().getPrivate(), Jwts.SIG.RS512);
            default -> throw new AssertionError(problem);
        }
        StepVerifier.create(verifier.verify(builder.compact())).expectErrorSatisfies(error ->
                assertThat((InvalidAccessTokenException) error).extracting(InvalidAccessTokenException::reason)
                        .isEqualTo(InvalidAccessTokenException.Reason.INVALID)).verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "wrong-signature", "issuer", "audience", "sub", "iat", "future-nbf"})
    void distinguishesExpiryOnlyAfterValidatingTheSignedClaims(String problem) {
        var builder = token().issuedAt(Date.from(NOW.minusSeconds(900)))
                .expiration(Date.from(NOW.minusSeconds(31)));
        switch (problem) {
            case "wrong-signature" -> builder.signWith(Jwts.SIG.RS256.keyPair().build().getPrivate(), Jwts.SIG.RS256);
            case "issuer" -> builder.issuer("other");
            case "audience" -> builder.audience().clear().add("other").and();
            case "sub" -> builder.subject(null);
            case "iat" -> builder.issuedAt(null);
            case "future-nbf" -> builder.notBefore(Date.from(NOW.plusSeconds(31)));
            case "expired" -> {
            }
            default -> throw new AssertionError(problem);
        }
        var expected = problem.equals("expired")
                ? InvalidAccessTokenException.Reason.EXPIRED : InvalidAccessTokenException.Reason.INVALID;
        StepVerifier.create(verifier.verify(builder.compact())).expectErrorSatisfies(error -> {
            assertThat(error).isInstanceOf(InvalidAccessTokenException.class);
            assertThat(((InvalidAccessTokenException) error).reason()).isEqualTo(expected);
        }).verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"malformed", "e30.e30.signature", "", "a.b.c.d", "a!aa.e30.signature"})
    void rejectsMalformedTokens(String token) {
        StepVerifier.create(verifier.verify(token)).expectError(InvalidAccessTokenException.class).verify();
    }

    @Test
    void rejectsHmacTokens() {
        var token = Jwts.builder().subject("account").signWith(Jwts.SIG.HS256.key().build()).compact();
        StepVerifier.create(verifier.verify(token)).expectError(InvalidAccessTokenException.class).verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"sub\":42", "\"iat\":\"not-a-date\"", "\"exp\":\"not-a-date\"",
            "\"iat\":\"1796256000\"", "\"exp\":\"1796256900\"", "\"aud\":42"})
    void rejectsInvalidClaimTypes(String invalidClaim) {
        String name = invalidClaim.substring(0, invalidClaim.indexOf(':'));
        String payload = "{\"iss\":\"issuer\",\"aud\":[\"gateway\"],\"sub\":\"account-uuid\","
                + "\"iat\":" + NOW.getEpochSecond() + ",\"exp\":" + NOW.plusSeconds(900).getEpochSecond() + "}";
        payload = payload.replaceAll(name + ":[^,}]+", invalidClaim);
        var token = Jwts.builder().header().keyId("key-1").and().content(payload)
                .signWith(KEY.getPrivate(), Jwts.SIG.RS256).compact();
        StepVerifier.create(verifier.verify(token)).expectError(InvalidAccessTokenException.class).verify();
    }

    @Test
    void neverFetchesUrlsSuppliedInTheToken() {
        var token = token().header().add("jku", "http://untrusted.invalid/keys")
                .add("x5u", "http://untrusted.invalid/cert").and().compact();
        StepVerifier.create(verifier.verify(token)).expectNextCount(1).verifyComplete();
    }

    @Test
    void acceptsArrayAudienceAndTheThirtySecondClockBoundary() {
        var token = token().audience().add("another").and().issuedAt(Date.from(NOW.plusSeconds(30)))
                .expiration(Date.from(NOW.plusSeconds(900))).compact();
        StepVerifier.create(verifier.verify(token)).expectNextCount(1).verifyComplete();
        var expired = token().issuedAt(Date.from(NOW.minusSeconds(900)))
                .expiration(Date.from(NOW.minusSeconds(30))).compact();
        StepVerifier.create(verifier.verify(expired)).expectNextCount(1).verifyComplete();
    }

    private JwtBuilder token() {
        return Jwts.builder().header().keyId("key-1").and().issuer("issuer").audience().add("gateway").and()
                .subject("account-uuid").issuedAt(Date.from(NOW)).expiration(Date.from(NOW.plusSeconds(900)))
                .signWith(KEY.getPrivate(), Jwts.SIG.RS256);
    }

    static String jwks(KeyPair pair, String kid) {
        return "{\"keys\":[" + Jwks.json(Jwks.builder().key((RSAPublicKey) pair.getPublic()).id(kid).build()) + "]}";
    }
}
