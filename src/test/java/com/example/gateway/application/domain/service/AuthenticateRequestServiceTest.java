package com.example.gateway.application.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.gateway.application.domain.model.AccessIdentity;
import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException.Reason;
import com.example.gateway.application.port.out.CheckSessionPort;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class AuthenticateRequestServiceTest {

    private static final AccessIdentity IDENTITY = new AccessIdentity("account-1", "jti-1", "session-1");

    private final AtomicBoolean issued = new AtomicBoolean();

    private AuthenticateRequestService service(boolean revoked, CheckSessionPort sessions) {
        return new AuthenticateRequestService(token -> Mono.just(IDENTITY), tokenId -> Mono.just(revoked),
                sessions, (accountId, target) -> {
                    issued.set(true);
                    return "internal-" + accountId + "-" + target;
                });
    }

    @Test
    void activeSessionIssuesInternalToken() {
        var forwarded = service(false, (accountId, sessionId) -> {
            assertThat(accountId).isEqualTo("account-1");
            assertThat(sessionId).isEqualTo("session-1");
            return Mono.empty();
        }).authenticate("token", "member-service").block();

        assertThat(forwarded.accountId()).isEqualTo("account-1");
        assertThat(forwarded.internalToken()).isEqualTo("internal-account-1-member-service");
    }

    @Test
    void inactiveSessionIsRejectedWithoutInternalToken() {
        var service = service(false, (accountId, sessionId) ->
                Mono.error(new InvalidAccessTokenException(Reason.SESSION_LOGGED_OUT)));

        assertThatThrownBy(() -> service.authenticate("token", "member-service").block())
                .isInstanceOfSatisfying(InvalidAccessTokenException.class,
                        error -> assertThat(error.reason()).isEqualTo(Reason.SESSION_LOGGED_OUT));
        assertThat(issued).isFalse();
    }

    @Test
    void sessionCheckFailureIsUnavailable() {
        var service = service(false, (accountId, sessionId) ->
                Mono.error(new AccessTokenVerificationUnavailableException()));

        assertThatThrownBy(() -> service.authenticate("token", "member-service").block())
                .isInstanceOf(AccessTokenVerificationUnavailableException.class);
        assertThat(issued).isFalse();
    }

    @Test
    void revokedTokenIsRejectedBeforeSessionCheck() {
        var checked = new AtomicBoolean();
        var service = service(true, (accountId, sessionId) -> {
            checked.set(true);
            return Mono.empty();
        });

        assertThatThrownBy(() -> service.authenticate("token", "member-service").block())
                .isInstanceOfSatisfying(InvalidAccessTokenException.class,
                        error -> assertThat(error.reason()).isEqualTo(Reason.REVOKED));
        assertThat(checked).isFalse();
    }
}
