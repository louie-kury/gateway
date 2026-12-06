package com.example.gateway.application.domain.model;

public class InvalidAccessTokenException extends RuntimeException {

    public enum Reason {
        INVALID, EXPIRED, REVOKED
    }

    private final Reason reason;

    public InvalidAccessTokenException() {
        this(Reason.INVALID, null);
    }

    public InvalidAccessTokenException(Throwable cause) {
        this(Reason.INVALID, cause);
    }

    public InvalidAccessTokenException(Reason reason) {
        this(reason, null);
    }

    public InvalidAccessTokenException(Reason reason, Throwable cause) {
        super(cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
