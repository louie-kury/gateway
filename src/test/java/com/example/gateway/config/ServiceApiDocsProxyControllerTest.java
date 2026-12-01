package com.example.gateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ServiceApiDocsProxyControllerTest {

	@ParameterizedTest
	@CsvSource({
			"BOARD-SERVICE, board-service, get, /api/boards",
			"member-service, member-service, get, /api/members/me",
			"auth-service, auth-service, post, /api/auth/login",
			"auth-service, auth-service, post, /api/auth/signup/email/code"
	})
	void publishesGatewayServerAndPreservesServicePath(String requestedId, String serviceId, String method, String path) {
		String spec = """
				{"openapi":"3.0.1","servers":[{"url":"http://internal"}],"paths":{"%s":{"%s":{"operationId":"example"}}}}
				""".formatted(path, method);
		var client = WebClient.builder().exchangeFunction(request -> {
			assertThat(request.url().toString()).isEqualTo("http://" + serviceId + "/api/docs");
			return Mono.just(ClientResponse.create(HttpStatus.OK).body(spec).build());
		});
		var response = new ServiceApiDocsProxyController(client, catalog(serviceId)).apiDocs(requestedId).block();
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		var document = JsonMapper.builder().build().readTree(response.getBody());
		assertThat(document.get("servers").size()).isOne();
		assertThat(document.at("/servers/0/url").asString()).isEqualTo("/" + serviceId);
		assertThat(document.get("paths").size()).isOne();
		assertThat(document.get("paths").get(path).get(method).get("operationId").asString()).isEqualTo("example");
	}

	@Test
	void returnsNotFoundWhenTheServiceHasNoApiDocs() {
		var client = WebClient.builder().exchangeFunction(request ->
				Mono.just(ClientResponse.create(HttpStatus.NOT_FOUND).build()));
		var response = new ServiceApiDocsProxyController(client, catalog("auth-service")).apiDocs("auth-service").block();
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(response.getBody()).isNull();
	}

	private static ServiceApiDocsCatalog catalog(String serviceId) {
		var discovery = mock(DiscoveryClient.class);
		when(discovery.getServices()).thenReturn(List.of(serviceId));
		return new ServiceApiDocsCatalog(discovery);
	}
}
