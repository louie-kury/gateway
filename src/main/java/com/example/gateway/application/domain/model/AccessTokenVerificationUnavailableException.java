package com.example.gateway.application.domain.model;

public class AccessTokenVerificationUnavailableException extends RuntimeException {

    public AccessTokenVerificationUnavailableException() {
    }

    public AccessTokenVerificationUnavailableException(Throwable cause) {
        super(cause);
    }
}
