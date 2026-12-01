package com.example.gateway.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

// 라우트가 선택된 요청은 Spring Cloud Gateway의 전역 필터를 거친다. 여기서 인증 후 다음 필터로 넘길지 결정한다.
@Component
public class AccessIdentityGatewayFilter implements GlobalFilter, Ordered {

	// 클래스를 인자로 넘기면 이 필터의 클래스 이름으로 로그를 남겨 출처를 구분할 수 있다.
	// log는 필터 내부에서만 쓰므로 private, 모든 인스턴스가 공유하므로 static, 참조를 다시 대입할 필요가 없으므로 final이다.
	private static final Logger log = LoggerFactory.getLogger(AccessIdentityGatewayFilter.class);

	// 두 상수는 HTTP 헤더의 이름이다. public static으로 공개해 테스트에서도 필터 객체 없이 같은 이름을 참조하고, final로 값을 고정한다.
	// X-Account-Id에는 액세스 토큰에서 확인한 계정 ID를 담는다.

	public static final String ACCOUNT_ID_HEADER = "X-Account-Id";
	// X-Internal-Token에는 같은 계정 ID를 내부 키로 서명한 JWT를 담아 다음 서비스가 서명을 검증할 수 있게 한다.
	public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
	// Authorization 값은 'Bearer 토큰값' 형태다. 끝 공백까지 접두사에 포함해야 방식 이름과 토큰을 구분할 수 있다.
	// 이 문자열은 필터 안의 bearerToken()에서만 사용하므로 private으로 둔다.
	private static final String BEARER_PREFIX = "Bearer ";
	private static final Pattern PUBLIC_POST_PATH = Pattern.compile("/board-service/api/posts(?:/[a-zA-Z0-9_-]+)?");

	// 액세스 토큰 검증과 내부 토큰 발급을 맡는다. private final 인스턴스 필드에 보관해 이 필터를 만들 때 받은 객체를 요청마다 재사용한다.
	private final GatewayTokenCodec tokenCodec;
	// 폐기 여부는 인터페이스를 통해 묻는다. 운영 시 Redis 구현과 테스트용 구현을 같은 자리에 전달할 수 있다.
	private final RevokedAccessTokenLookup revokedAccessTokenLookup;

	// Spring이 @Component인 이 필터를 만들 때, 두 매개변수 타입에 맞는 빈을 찾아 전달한다. 생성자가 하나여서 @Autowired를 생략할 수 있다.
	// this.tokenCodec은 필드이고 오른쪽 tokenCodec은 전달받은 매개변수다. 두 대입문이 필수 의존성을 생성 시점에 초기화한다.
	public AccessIdentityGatewayFilter(GatewayTokenCodec tokenCodec, RevokedAccessTokenLookup revokedAccessTokenLookup) {
		this.tokenCodec = tokenCodec;
		this.revokedAccessTokenLookup = revokedAccessTokenLookup;
	}

	@Override
	public int getOrder() {
		// 순서 값이 작을수록 요청을 먼저 처리하므로, 라우팅 전에 신원 헤더를 정리할 수 있다.
		return -100;
	}

	@Override
	public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
		// exchange에는 이번 HTTP 요청과 응답이 함께 있다. chain.filter(exchange)를 호출하면 다음 필터가 같은 요청을 이어받는다.
		// 반환형 Mono<Void>는 응답 본문 값 대신 비동기 처리의 완료 또는 오류를 알린다. 401을 직접 쓰는 분기도 같은 타입을 반환한다.
		ServerHttpRequest request = exchange.getRequest();
		// 공개 요청은 토큰 검사를 건너뛴다. 이때도 클라이언트가 보낸 내부 신원 헤더는 제거한다.
		if (!requiresAccessToken(request)) {
			// 예를 들어 POST /auth-service/api/auth/login은 로그인 전에도 호출해야 한다. null 두 개는 내부 신원 헤더를 비워 전달하라는 뜻이다.
			return chain.filter(withoutClientIdentity(exchange, null, null));
		}
		// 보호 경로에서는 Authorization 헤더의 Bearer 뒤에 있는 JWT를 읽는다. 값이 없거나 형식이 다르면 401로 종료한다.
		String token = bearerToken(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
		if (token == null) {
			return unauthorized(exchange);
		}
		GatewayTokenCodec.AccessIdentity identity;
		try {
			// Bearer 문자열을 추출한 것만으로는 사용자를 알 수 없다. 서명과 필수 항목을 검증한 뒤 얻은 accountId를 이후 단계에서 사용한다.
			identity = tokenCodec.parseAccessToken(token);
		} catch (GatewayTokenCodec.InvalidAccessTokenException exception) {
			return unauthorized(exchange);
		}
		// 서명과 만료 검사를 통과한 토큰도 폐기될 수 있다. 비동기 조회 결과가 도착하면 flatMap 안에서 다음 단계를 결정한다.
		return revokedAccessTokenLookup.isRevoked(identity.tokenId())
				// isRevoked가 Boolean을 내보내면 이 함수가 실행된다. 두 분기 모두 Mono<Void>를 반환하므로
				// flatMap을 쓰면 401 응답 쓰기나 다음 필터 실행이 끝날 때까지 하나의 처리 흐름으로 이어진다.
				.flatMap(revoked -> {
					if (Boolean.TRUE.equals(revoked)) {
						return unauthorized(exchange);
					}
					String internalToken = tokenCodec.issueInternalToken(identity.accountId());
					log.info("사용자 키 전달: 액세스 토큰 sub={} 를 X-Account-Id 와 서명한 X-Internal-Token 으로 바꿔 {} {} 에 전달",
							identity.accountId(), request.getMethod(), request.getURI().getPath());
					return chain.filter(withoutClientIdentity(exchange, identity.accountId(), internalToken));
				})
				// 이 오류 처리는 폐기 조회부터 다음 필터 실행까지 감싼다. 이 구간의 오류 신호도 401 응답으로 처리한다.
				.onErrorResume(exception -> unauthorized(exchange));
	}

	static boolean requiresAccessToken(ServerHttpRequest request) {
		String path = request.getURI().getRawPath();
		if (isPublicInfrastructure(path)) {
			return false;
		}
		// 게시판 목록과 게시글 목록·상세만 공개한다. 같은 경로의 쓰기 요청은 인증을 거친다.
		if (HttpMethod.GET.equals(request.getMethod())
				&& ("/board-service/api/boards".equals(path) || PUBLIC_POST_PATH.matcher(path).matches())) {
			return false;
		}
		// 로그인 예외는 메서드와 경로가 모두 일치해야 한다. 예를 들어 GET /auth-service/api/auth/login은 인증이 필요하다.
		if (HttpMethod.POST.equals(request.getMethod())
				&& ("/auth-service/api/auth/sign-up".equals(path) || "/auth-service/api/auth/login".equals(path))) {
			return false;
		}
		// 새로 등록한 서비스도 공개 예외에 해당하는 요청만 비회원에게 허용한다.
		return true;
	}

	private static boolean isPublicInfrastructure(String path) {
		// 서비스 문서 조회는 전용 WebFlux 컨트롤러가 처리한다. 업무 라우트에는 문서 경로 예외가 필요하지 않다.
		return path.equals("/swagger-ui")
				|| path.startsWith("/swagger-ui/")
				|| path.equals("/swagger-ui.html")
				|| path.equals("/swagger-services-config")
				|| path.equals("/actuator/health")
				|| path.startsWith("/actuator/health/");
	}

	private static String bearerToken(String authorization) {
		if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
			return null;
		}
		String token = authorization.substring(BEARER_PREFIX.length()).trim();
		return token.isEmpty() ? null : token;
	}

	private static ServerWebExchange withoutClientIdentity(ServerWebExchange exchange, String accountId, String internalToken) {
		ServerHttpRequest request = exchange.getRequest().mutate()
				.headers(headers -> {
					// 요청자가 계정 ID를 임의로 지정할 수 없도록 기존 값을 먼저 지운다. 인증된 경우에만 게이트웨이가 만든 두 값을 채운다.
					headers.remove(ACCOUNT_ID_HEADER);
					headers.remove(INTERNAL_TOKEN_HEADER);
					if (accountId != null) {
						headers.set(ACCOUNT_ID_HEADER, accountId);
						headers.set(INTERNAL_TOKEN_HEADER, internalToken);
					}
				})
				.build();
		// 헤더를 바꿔 만든 요청을 새 exchange에 넣는다. 다음 필터에 이 exchange를 넘겨야 수정한 헤더가 보인다.
		// 위에서 조정하는 것은 내부 신원 헤더 두 개뿐이므로 원래 Authorization 헤더도 함께 전달된다.
		return exchange.mutate().request(request).build();
	}

	private static Mono<Void> unauthorized(ServerWebExchange exchange) {
		byte[] body = "{\"code\":\"UNAUTHORIZED\",\"message\":\"인증이 필요합니다.\"}"
				.getBytes(StandardCharsets.UTF_8);
		exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
		exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
		// UTF-8로 만든 JSON을 버퍼 하나에 담아 응답에 쓴다. 호출자가 이 작업을 바로 반환하므로 인증 실패 분기에서는 다음 필터를 호출하지 않는다.
		return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
	}
}
