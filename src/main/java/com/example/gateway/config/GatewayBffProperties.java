package com.example.gateway.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.bff")
public class GatewayBffProperties {

    private String internalKey;
    private List<String> allowedPeers = List.of();

    public String getInternalKey() {
        return internalKey;
    }

    public void setInternalKey(String internalKey) {
        this.internalKey = internalKey;
    }

    public List<String> getAllowedPeers() {
        return allowedPeers;
    }

    public void setAllowedPeers(List<String> allowedPeers) {
        this.allowedPeers = allowedPeers == null ? List.of() : allowedPeers;
    }
}
