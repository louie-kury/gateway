package com.example.gateway.adapter.out.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import io.jsonwebtoken.Jwts;
import java.net.URI;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class JwksPublicKeyProviderTest {

    private static final KeyPair KEY = Jwts.SIG.RS256.keyPair().build();
    private final MutableClock clock = new MutableClock();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<Mono<ClientResponse>> response = new AtomicReference<>(ok("key-1"));
    private final JwksPublicKeyProvider provider = new JwksPublicKeyProvider(
            WebClient.builder().exchangeFunction(request -> {
                calls.incrementAndGet();
                return response.get();
            }).build(), URI.create("http://localhost/jwks"), clock);

    @Test
    void cachesForFiveMinutesAndNeverUsesExpiredKeysDuringAnOutage() {
        assertThat(provider.find("key-1").block()).isEqualTo(KEY.getPublic());
        response.set(Mono.error(new IllegalStateException("offline")));
        clock.advance(299);
        assertThat(provider.find("key-1").block()).isEqualTo(KEY.getPublic());
        assertThat(calls).hasValue(1);
        clock.advance(1);
        StepVerifier.create(provider.find("key-1"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(calls).hasValue(2);
    }

    @Test
    void limitsAllAttemptsForThirtySecondsIncludingFailedAttempts() {
        response.set(Mono.error(new IllegalStateException("offline")));
        StepVerifier.create(provider.find("key-1"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        clock.advance(29);
        StepVerifier.create(provider.find("other"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(calls).hasValue(1);
        clock.advance(1);
        response.set(ok("key-1"));
        assertThat(provider.find("key-1").block()).isEqualTo(KEY.getPublic());
        assertThat(calls).hasValue(2);
    }

    @Test
    void mergesConcurrentRequestsAndClassifiesUnknownKidsOnlyAfterSuccessfulRefresh() {
        var pending = Sinks.<ClientResponse>one();
        response.set(pending.asMono());
        var first = provider.find("key-1").toFuture();
        var missing = provider.find("missing").toFuture();
        var second = provider.find("key-1").toFuture();
        assertThat(calls).hasValue(1);
        pending.tryEmitValue(ClientResponse.create(HttpStatus.OK)
                .body(JwksAccessTokenVerifierTest.jwks(KEY, "key-1")).build());
        assertThat(first.join()).isEqualTo(KEY.getPublic());
        assertThat(second.join()).isEqualTo(KEY.getPublic());
        assertThat(missing).hasFailedWithThrowableThat().isInstanceOf(InvalidAccessTokenException.class);
        StepVerifier.create(provider.find("missing"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(calls).hasValue(1);
    }

    @Test
    void refreshesUnknownKidsAndSupportsKeyRotation() {
        provider.find("key-1").block();
        clock.advance(30);
        response.set(ok("key-2"));
        assertThat(provider.find("key-2").block()).isEqualTo(KEY.getPublic());
        assertThat(calls).hasValue(2);
        clock.advance(30);
        StepVerifier.create(provider.find("key-1")).expectError(InvalidAccessTokenException.class).verify();
        assertThat(calls).hasValue(3);
    }

    @Test
    void timesOutAfterTwoSecondsWithoutRetrying() {
        response.set(Mono.never());
        StepVerifier.withVirtualTime(() -> provider.find("key-1"))
                .thenAwait(Duration.ofSeconds(2))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(calls).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-json", "{}", "{\"keys\":[{}]}"})
    void rejectsEmptyOrMalformedResponses(String body) {
        response.set(Mono.just(ClientResponse.create(HttpStatus.OK).body(body).build()));
        StepVerifier.create(provider.find("key-1"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 404, 500})
    void rejectsHttpFailureWithoutRetrying(int status) {
        response.set(Mono.just(ClientResponse.create(org.springframework.http.HttpStatusCode.valueOf(status))
                .body(JwksAccessTokenVerifierTest.jwks(KEY, "key-1")).build()));
        StepVerifier.create(provider.find("key-1"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(calls).hasValue(1);
    }

    @Test
    void failedRefreshDoesNotDiscardStillValidCachedKeys() {
        provider.find("key-1").block();
        clock.advance(30);
        response.set(Mono.error(new IllegalStateException("offline")));
        StepVerifier.create(provider.find("new-key"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
        assertThat(provider.find("key-1").block()).isEqualTo(KEY.getPublic());
        assertThat(calls).hasValue(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"use\":\"enc\",", "\"alg\":\"RS512\",", "\"key_ops\":[\"sign\"],"})
    void doesNotSelectKeysUnsuitableForRs256Verification(String metadata) {
        String body = JwksAccessTokenVerifierTest.jwks(KEY, "key-1").replace("\"kid\":", metadata + "\"kid\":");
        response.set(Mono.just(ClientResponse.create(HttpStatus.OK).body(body).build()));
        StepVerifier.create(provider.find("key-1")).expectError(InvalidAccessTokenException.class).verify();
    }

    @Test
    void rejectsAmbiguousKeyIds() {
        String first = JwksAccessTokenVerifierTest.jwks(KEY, "key-1");
        String second = JwksAccessTokenVerifierTest.jwks(Jwts.SIG.RS256.keyPair().build(), "key-1");
        String body = first.substring(0, first.length() - 2) + "," + second.substring(9);
        response.set(Mono.just(ClientResponse.create(HttpStatus.OK).body(body).build()));
        StepVerifier.create(provider.find("key-1"))
                .expectError(AccessTokenVerificationUnavailableException.class).verify();
    }

    @Test
    void successfulEmptySetMeansUnknownKid() {
        response.set(Mono.just(ClientResponse.create(HttpStatus.OK).body("{\"keys\":[]}").build()));
        StepVerifier.create(provider.find("key-1")).expectError(InvalidAccessTokenException.class).verify();
    }

    private static Mono<ClientResponse> ok(String kid) {
        return Mono.just(ClientResponse.create(HttpStatus.OK)
                .body(JwksAccessTokenVerifierTest.jwks(KEY, kid)).build());
    }

    private static class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-03T00:00:00Z");

        void advance(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
