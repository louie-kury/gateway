package com.example.gateway.adapter.out.jwt;

import com.example.gateway.application.port.out.IssueInternalTokenPort;
import com.example.gateway.application.port.out.IssueAuthServiceTokenPort;
import io.jsonwebtoken.Jwts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;

public class HmacInternalTokenIssuer implements IssueInternalTokenPort, IssueAuthServiceTokenPort {

    private final SecretKey internalKey;
    private final Duration internalTtl;
    private final Clock clock;

    public HmacInternalTokenIssuer(SecretKey internalKey, Duration internalTtl, Clock clock) {
        this.internalKey = internalKey;
        this.internalTtl = internalTtl;
        this.clock = clock;
    }

    @Override
    public String issueInternalToken(String accountId, String targetService) {
        if (targetService == null || targetService.isBlank()) {
            throw new IllegalArgumentException("내부 토큰의 대상 서비스가 필요합니다.");
        }
        Instant now = clock.instant();
        return Jwts.builder()
                .issuer("gateway")
                .audience().add(targetService).and()
                .id(UUID.randomUUID().toString())
                .subject(accountId)
                .claim("accountId", accountId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(internalTtl)))
                .signWith(internalKey)
                .compact();
    }

    @Override
    public String issueAuthServiceToken(String scope) {
        if (!"profiles:create".equals(scope) && !"profiles:withdraw".equals(scope)
                && !"nicknames:read".equals(scope)) {
            throw new IllegalArgumentException("Auth 서비스의 허용된 권한이 필요합니다.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        return Jwts.builder()
                .issuer("gateway")
                .audience().add("member-service").and()
                .id(UUID.randomUUID().toString())
                .subject("auth-service")
                .claim("scope", scope)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(60)))
                .signWith(internalKey)
                .compact();
    }
}
