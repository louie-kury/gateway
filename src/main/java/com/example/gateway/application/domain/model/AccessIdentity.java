package com.example.gateway.application.domain.model;

// tokenId는 Auth가 jti를 발급하지 않으면 null이다.
public record AccessIdentity(String accountId, String tokenId) {
}
