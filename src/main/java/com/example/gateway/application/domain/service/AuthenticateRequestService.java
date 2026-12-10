package com.example.gateway.application.domain.service;

import com.example.gateway.application.domain.model.ForwardedIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import com.example.gateway.application.port.out.CheckSessionPort;
import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import reactor.core.publisher.Mono;

public class AuthenticateRequestService implements AuthenticateRequestUseCase {

    private final VerifyAccessTokenPort verifier;
    private final RevokedAccessTokenLookup revokedTokens;
    private final CheckSessionPort sessions;
    private final IssueInternalTokenPort issuer;

    public AuthenticateRequestService(VerifyAccessTokenPort verifier, RevokedAccessTokenLookup revokedTokens,
            CheckSessionPort sessions, IssueInternalTokenPort issuer) {
        this.verifier = verifier;
        this.revokedTokens = revokedTokens;
        this.sessions = sessions;
        this.issuer = issuer;
    }

    @Override
    public Mono<ForwardedIdentity> authenticate(String token, String targetService) {
        return verifier.verify(token)
                .flatMap(identity -> (identity.tokenId() == null
                        ? Mono.just(false) : revokedTokens.isRevoked(identity.tokenId()))
                        .flatMap(revoked -> {
                            if (Boolean.TRUE.equals(revoked)) {
                                return Mono.error(new InvalidAccessTokenException(
                                        InvalidAccessTokenException.Reason.REVOKED));
                            }
                            // 로그아웃·탈퇴·새 로그인으로 종료된 세션은 토큰 만료 전이라도 여기서 거부한다.
                            return sessions.check(identity.accountId(), identity.sessionId());
                        })
                        .then(Mono.fromSupplier(() -> new ForwardedIdentity(
                                identity.accountId(),
                                issuer.issueInternalToken(identity.accountId(), targetService)))));
    }
}
