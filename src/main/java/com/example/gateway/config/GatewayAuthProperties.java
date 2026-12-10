package com.example.gateway.config;

import java.time.Duration;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "gateway.auth")
public class GatewayAuthProperties {

    private String issuer;
    private String audience;
    private URI jwksUri;
    private URI sessionCheckUri;
    private String sessionCheckKey;
    private String internalTokenSecret;
    private Duration internalTokenTtl = Duration.ofSeconds(60);
    private String revocation = "redis";

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public String getAudience() {
        return audience;
    }

    public void setAudience(String audience) {
        this.audience = audience;
    }

    public URI getJwksUri() {
        return jwksUri;
    }

    public void setJwksUri(URI jwksUri) {
        this.jwksUri = jwksUri;
    }

    public URI getSessionCheckUri() {
        return sessionCheckUri;
    }

    public void setSessionCheckUri(URI sessionCheckUri) {
        this.sessionCheckUri = sessionCheckUri;
    }

    public String getSessionCheckKey() {
        return sessionCheckKey;
    }

    public void setSessionCheckKey(String sessionCheckKey) {
        this.sessionCheckKey = sessionCheckKey;
    }

    public String getInternalTokenSecret() {
        return internalTokenSecret;
    }

    public void setInternalTokenSecret(String internalTokenSecret) {
        this.internalTokenSecret = internalTokenSecret;
    }

    public Duration getInternalTokenTtl() {
        return internalTokenTtl;
    }

    public void setInternalTokenTtl(Duration internalTokenTtl) {
        this.internalTokenTtl = internalTokenTtl;
    }

    public String getRevocation() {
        return revocation;
    }

    public void setRevocation(String revocation) {
        this.revocation = revocation;
    }
}
