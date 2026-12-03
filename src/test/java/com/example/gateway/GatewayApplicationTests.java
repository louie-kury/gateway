package com.example.gateway;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.ActiveProfiles;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Import(MemoryRevocationConfiguration.class)
class GatewayApplicationTests {

	@Autowired
	private RouteLocator routeLocator;

	@ParameterizedTest(name = "{0} {1} -> {2}")
	@CsvSource({
			"POST, /auth-service/api/auth/login, /api/auth/login",
			"POST, /auth-service/api/auth/signup/email/code, /api/auth/signup/email/code",
			"POST, /auth-service/api/auth/signup/caregiver, /api/auth/signup/caregiver",
			"GET, /member-service/api/members/me, /api/members/me",
			"GET, /board-service/api/boards, /api/boards",
			"GET, /board-service/api/posts/42, /api/posts/42",
			"GET, /pet-service/api/pets, /api/pets",
			"GET, /media-service/api/media, /api/media",
			"POST, /comment-service/api/comment, /api/comment",
			"GET, /notification-service/api/notifications, /api/notifications"
	})
	void routesToOwningService(String method, String externalPath, String internalPath) {
		var exchange = MockServerWebExchange.from(
				MockServerHttpRequest.method(HttpMethod.valueOf(method), externalPath + "?page=1"));
		var routes = matchingRoutes(exchange).collectList().block();
		assertThat(routes).as("matching routes for %s", externalPath).hasSize(1);
		Route route = routes.get(0);
		String serviceId = externalPath.split("/")[1];
		assertThat(route.getId()).isEqualTo(serviceId);
		assertThat(route.getUri().toString()).isEqualTo("lb://" + serviceId);
		var forwardedUri = new AtomicReference<URI>();
		GatewayFilterChain chain = forwarded -> {
			forwardedUri.set(forwarded.getRequest().getURI());
			return Mono.empty();
		};
		var filters = route.getFilters();
		for (int i = filters.size() - 1; i >= 0; i--) {
			var filter = filters.get(i);
			var next = chain;
			chain = current -> filter.filter(current, next);
		}
		chain.filter(exchange).block();
		assertThat(forwardedUri.get()).isNotNull();
		assertThat(forwardedUri.get().getRawPath()).isEqualTo(internalPath);
		assertThat(forwardedUri.get().getRawQuery()).isEqualTo("page=1");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"/moderation-service/api/reports",
			"/matching-service/api/consultations",
			"/clinic-service/api/hospitals", "/unknown-service/api/boards",
			"/api/boards", "/api/auth/login", "/auth-service/api/boards",
			"/member-service/actuator", "/board-service/actuator"
	})
	void hasNoBusinessRouteForUnregisteredPaths(String path) {
		var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
		assertThat(matchingRoutes(exchange).collectList().block()).isEmpty();
	}

	private Flux<Route> matchingRoutes(MockServerWebExchange exchange) {
		return routeLocator.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange));
	}

}
