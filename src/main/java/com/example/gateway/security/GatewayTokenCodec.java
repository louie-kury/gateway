package com.example.gateway.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Component
public class GatewayTokenCodec {

	static final String ACCOUNT_ID = "accountId";
	private static final String ACCESS_TYPE = "access";

	private final SecretKey accessKey;
	private final SecretKey internalKey;
	private final Duration internalTtl;

	public GatewayTokenCodec(GatewayAuthProperties properties) {
		this.accessKey = hmac(properties.getAccessTokenSecret(), "gateway.auth.access-token-secret");
		this.internalKey = hmac(properties.getInternalTokenSecret(), "gateway.auth.internal-token-secret");
		// 외부 액세스 토큰 검증과 내부 토큰 서명에 서로 다른 키를 쓰도록 시작 시점에 확인한다.
		if (properties.getAccessTokenSecret().equals(properties.getInternalTokenSecret())) {
			throw new IllegalStateException("액세스 토큰 비밀과 내부 토큰 비밀은 달라야 합니다.");
		}
		// TTL은 발급한 내부 토큰을 쓸 수 있는 기간이다. 기본값은 60초이며, 설정값이 0 이하이거나 5분을 초과하면 시작할 때 오류가 난다.
		Duration ttl = properties.getInternalTokenTtl() == null ? Duration.ofSeconds(60) : properties.getInternalTokenTtl();
		if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofMinutes(5)) > 0) {
			throw new IllegalStateException("gateway.auth.internal-token-ttl 은 5분 이하이어야 합니다.");
		}
		this.internalTtl = ttl;
	}

	public AccessIdentity parseAccessToken(String token) {
		try {
			// 파서가 서명과 만료 시각(있는 경우)을 검증한다. 검증된 본문에서만 계정과 토큰 정보를 읽는다.
			Claims claims = Jwts.parser().verifyWith(accessKey).build().parseSignedClaims(token).getPayload();
			// Claims는 JWT 본문에 담긴 항목들이다. 같은 계정에 토큰을 두 번 발급하면 sub는 같을 수 있지만 jti로 각 토큰을 구분한다.
			String accountId = claims.getSubject();
			String loginId = claims.get("loginId", String.class);
			String type = claims.get("type", String.class);
			String tokenId = claims.getId();
			// sub는 계정 ID, jti는 개별 토큰의 폐기 조회 키다. 용도가 access인지, 필수 정보와 만료 시각이 모두 있는지도 확인한다.
			if (!ACCESS_TYPE.equals(type) || isBlank(accountId) || isBlank(loginId) || isBlank(tokenId) || claims.getExpiration() == null) {
				throw new InvalidAccessTokenException();
			}
			// 필터는 tokenId로 폐기 여부를 확인하고 accountId로 내부 토큰을 발급한다. loginId는 여기서 필수값으로 검사하지만 신원 헤더에는 넣지 않는다.
			return new AccessIdentity(accountId, tokenId, loginId);
		} catch (JwtException | IllegalArgumentException exception) {
			throw new InvalidAccessTokenException();
		}
	}

	public String issueInternalToken(String accountId) {
		// 다음 서비스에 전달할 계정 ID를 내부 전용 키로 서명한다. 새 jti와 짧은 만료 시간을 가진 별도 JWT가 발급된다.
		Instant now = Instant.now();
		return Jwts.builder()
				.id(UUID.randomUUID().toString())
				// sub와 사용자 정의 항목 accountId에는 같은 계정 ID를 담는다. 위에서 생성한 UUID는 이 내부 토큰 자체의 식별자다.
				.subject(accountId)
				.claim(ACCOUNT_ID, accountId)
				// iat에는 발급 시각, exp에는 발급 시각에 TTL을 더한 만료 시각을 기록한다. 예를 들어 TTL이 60초라면 12:00 발급분은 12:01에 만료된다.
				.issuedAt(Date.from(now))
				.expiration(Date.from(now.plus(internalTtl)))
				.signWith(internalKey)
				.compact();
	}

	// 내부 토큰을 읽을 때는 발급에 사용한 내부 키로 서명을 확인한다.
	public Claims parseInternalToken(String token) {
		return Jwts.parser().verifyWith(internalKey).build().parseSignedClaims(token).getPayload();
	}

	private static SecretKey hmac(String secret, String name) {
		// 키 길이는 UTF-8로 변환한 바이트 수를 기준으로 검사한다. 한글처럼 한 글자가 여러 바이트인 문자열에서는 글자 수와 다를 수 있다.
		if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
			throw new IllegalStateException(name + " 는 HS256용으로 32바이트 이상이어야 합니다.");
		}
		return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public record AccessIdentity(String accountId, String tokenId, String loginId) {
	}

	public static class InvalidAccessTokenException extends RuntimeException {
	}
}
