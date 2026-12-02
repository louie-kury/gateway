package com.example.gateway.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

// gateway.auth 설정을 바인딩한다. 두 비밀 키는 토큰 용도별로 사용하고, TTL은 내부 토큰 발급 후 유효한 시간을 정한다.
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
