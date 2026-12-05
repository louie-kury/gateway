package com.example.gateway.application.domain.service;

import com.example.gateway.application.domain.model.InvalidServiceCredentialException;
import com.example.gateway.application.domain.model.ServiceAuthenticationUnavailableException;
import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.out.IssueAuthServiceTokenPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public class AuthenticateAuthService implements AuthenticateAuthServiceUseCase {

    private final byte[] expectedKey;
    private final IssueAuthServiceTokenPort issuer;

    public AuthenticateAuthService(String serviceKey, IssueAuthServiceTokenPort issuer) {
        this.expectedKey = serviceKey == null ? new byte[0] : serviceKey.getBytes(StandardCharsets.UTF_8);
        this.issuer = issuer;
    }

    @Override
    public String authenticate(String serviceKey, String scope) {
        if (expectedKey.length == 0) {
            throw new ServiceAuthenticationUnavailableException();
        }
        if (serviceKey == null || !MessageDigest.isEqual(expectedKey, serviceKey.getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidServiceCredentialException();
        }
        return issuer.issueAuthServiceToken(scope);
    }
}
