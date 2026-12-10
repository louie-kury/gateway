package com.example.gateway.application.domain.model;

// tokenId는 Auth가 jti를 발급하지 않으면 null이다. sessionId는 Auth 세션 상태 확인에 쓰는 sid 클레임이다.
public record AccessIdentity(String accountId, String tokenId, String sessionId) {
}
