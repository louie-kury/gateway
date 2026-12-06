package com.example.gateway.application.domain.service;

import com.example.gateway.application.domain.model.ForwardedIdentity;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.port.in.AuthenticateRequestUseCase;
import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.RevokedAccessTokenLookup;
import com.example.gateway.application.port.out.VerifyAccessTokenPort;
import reactor.core.publisher.Mono;

public class AuthenticateRequestService implements AuthenticateRequestUseCase {

    private final VerifyAccessTokenPort verifier;
    private final RevokedAccessTokenLookup revokedTokens;
    private final IssueInternalTokenPort issuer;

    public AuthenticateRequestService(
            VerifyAccessTokenPort verifier, RevokedAccessTokenLookup revokedTokens, IssueInternalTokenPort issuer) {
        this.verifier = verifier;
        this.revokedTokens = revokedTokens;
        this.issuer = issuer;
    }

    @Override
    public Mono<ForwardedIdentity> authenticate(String token, String targetService) {
        return verifier.verify(token)
                .flatMap(identity -> (identity.tokenId() == null
                        ? Mono.just(false) : revokedTokens.isRevoked(identity.tokenId()))
                        .map(revoked -> {
                            if (Boolean.TRUE.equals(revoked)) {
                                throw new InvalidAccessTokenException(InvalidAccessTokenException.Reason.REVOKED);
                            }
                            return new ForwardedIdentity(
                                    identity.accountId(),
                                    issuer.issueInternalToken(identity.accountId(), targetService));
                        }));
    }
}
