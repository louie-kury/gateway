package com.example.gateway.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "gateway.auth")
public class GatewayAuthProperties {

    private String accessTokenSecret;
    private String internalTokenSecret;
    private Duration internalTokenTtl = Duration.ofSeconds(60);
    private String revocation = "redis";

    public String getAccessTokenSecret() {
        return accessTokenSecret;
    }

    public void setAccessTokenSecret(String accessTokenSecret) {
        this.accessTokenSecret = accessTokenSecret;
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
