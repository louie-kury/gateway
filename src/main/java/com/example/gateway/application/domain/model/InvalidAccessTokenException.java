package com.example.gateway.application.domain.model;

public class InvalidAccessTokenException extends RuntimeException {

    public InvalidAccessTokenException() {
    }

    public InvalidAccessTokenException(Throwable cause) {
        super(cause);
    }
}
