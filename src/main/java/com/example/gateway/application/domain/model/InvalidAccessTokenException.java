package com.example.gateway.application.domain.model;

public class InvalidAccessTokenException extends RuntimeException {

    public enum Reason {
        INVALID, EXPIRED, REVOKED,
        // Auth 세션 상태 확인의 비활성 사유. 이름이 Auth reason 값과 같아야 한다.
        SESSION_REPLACED, SESSION_LOGGED_OUT, SESSION_COMPROMISED, SESSION_EXPIRED, SESSION_INVALID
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
