package com.example.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest
@ActiveProfiles("test")
@Import(MemoryRevocationConfiguration.class)
class SwaggerRoutingTests {

	private static DisposableServer board;

	@DynamicPropertySource
	static void registerBoard(DynamicPropertyRegistry properties) {
		board = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes.get("/api/docs",
				(request, response) -> response.header("Content-Type", "application/json").sendString(Mono.just("""
						{"openapi":"3.0.1","paths":{"/api/boards":{"get":{}}}}
						""")))).bindNow();
		properties.add("spring.cloud.discovery.client.simple.instances.board-service[0].uri",
				() -> "http://127.0.0.1:" + board.port());
	}

	@AfterAll
	static void stopBoard() {
		if (board != null) {
			board.disposeNow();
		}
	}

	@Test
	void servesDiscoveredDocsAheadOfTheMatchingBoardBusinessRoute(@Autowired ApplicationContext context) {
		var client = WebTestClient.bindToApplicationContext(context).build();
		client.get().uri("/swagger-services-config").exchange().expectStatus().isOk()
				.expectBody().jsonPath("$.urls[0].url").isEqualTo("/board-service/api/docs");
		client.get().uri("/board-service/api/docs").exchange().expectStatus().isOk()
				.expectBody().jsonPath("$.servers[0].url").isEqualTo("/board-service")
				.jsonPath("$.paths['/api/boards'].get").exists();
		client.get().uri("/missing-service/api/docs").exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("API_DOCS_NOT_FOUND");
		client.get().uri("/board-service/api/docs/private").exchange().expectStatus().isUnauthorized();
	}
}
