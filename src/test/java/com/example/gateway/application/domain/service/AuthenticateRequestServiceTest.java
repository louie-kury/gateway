package com.example.gateway.application.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class AuthenticateRequestServiceTest {

    private final VerifyAccessTokenPort verifier = mock(VerifyAccessTokenPort.class);
    private final RevokedAccessTokenLookup revokedTokens = mock(RevokedAccessTokenLookup.class);
    private final IssueInternalTokenPort issuer = mock(IssueInternalTokenPort.class);
    private final AuthenticateRequestService service = new AuthenticateRequestService(verifier, revokedTokens, issuer);

    @Test
    void authTokensWithoutJtiNeverQueryRedis() {
        when(verifier.verify("input")).thenReturn(Mono.just(new AccessIdentity("account", null)));
        when(issuer.issueInternalToken("account", "media-service")).thenReturn("internal");

        StepVerifier.create(service.authenticate("input", "media-service"))
                .assertNext(identity -> assertThat(identity.internalToken()).isEqualTo("internal"))
                .verifyComplete();

        verifyNoInteractions(revokedTokens);
    }

    @Test
    void verifiesThenChecksRevocationBeforeIssuingTheInternalToken() {
        when(verifier.verify("input")).thenReturn(Mono.just(new AccessIdentity("account", "jti")));
        when(revokedTokens.isRevoked("jti")).thenReturn(Mono.just(false));
        when(issuer.issueInternalToken("account", "media-service")).thenReturn("internal");

        StepVerifier.create(service.authenticate("input", "media-service"))
                .assertNext(identity -> {
                    assertThat(identity.accountId()).isEqualTo("account");
                    assertThat(identity.internalToken()).isEqualTo("internal");
                })
                .verifyComplete();

        var order = inOrder(verifier, revokedTokens, issuer);
        order.verify(verifier).verify("input");
        order.verify(revokedTokens).isRevoked("jti");
        order.verify(issuer).issueInternalToken("account", "media-service");
    }

    @Test
    void invalidTokensNeverReachRevocationOrIssuing() {
        when(verifier.verify("input")).thenReturn(Mono.error(new InvalidAccessTokenException()));

        StepVerifier.create(service.authenticate("input", "media-service"))
                .expectError(InvalidAccessTokenException.class).verify();

        verifyNoInteractions(revokedTokens, issuer);
    }

    @Test
    void revokedTokensNeverIssueAnInternalToken() {
        when(verifier.verify("input")).thenReturn(Mono.just(new AccessIdentity("account", "jti")));
        when(revokedTokens.isRevoked("jti")).thenReturn(Mono.just(true));

        StepVerifier.create(service.authenticate("input", "media-service"))
                .expectError(InvalidAccessTokenException.class).verify();

        verifyNoInteractions(issuer);
    }

    @Test
    void revocationFailureDoesNotBecomeAnAllowedRequest() {
        when(verifier.verify("input")).thenReturn(Mono.just(new AccessIdentity("account", "jti")));
        when(revokedTokens.isRevoked("jti")).thenReturn(Mono.error(new IllegalStateException("unavailable")));

        StepVerifier.create(service.authenticate("input", "media-service"))
                .expectError(IllegalStateException.class).verify();

        verifyNoInteractions(issuer);
    }
}
