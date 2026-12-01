package com.example.gateway.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Locale;

/**
 * 유레카에 등록된 서비스의 /api/docs를 게이트웨이가 읽어 Swagger UI에 넘긴다.
 * 이 경로는 액세스 토큰과 내부 토큰 없이 열린다. 업무 API는 열지 않는다.
 */
@RestController
public class ServiceApiDocsProxyController {

	private final WebClient webClient;
	private final ServiceApiDocsCatalog catalog;
	private final JsonMapper jsonMapper = JsonMapper.builder().build();

	ServiceApiDocsProxyController(@LoadBalanced WebClient.Builder loadBalancedWebClientBuilder, ServiceApiDocsCatalog catalog) {
		this.webClient = loadBalancedWebClientBuilder.build();
		this.catalog = catalog;
	}

	@GetMapping("/{serviceId}/api/docs")
	public Mono<ResponseEntity<String>> apiDocs(@PathVariable String serviceId) {
		String normalized = serviceId.toLowerCase(Locale.ROOT);
		if (!catalog.serviceIds().contains(normalized)) {
			return Mono.just(ResponseEntity.notFound().build());
		}
		return webClient.get()
				.uri("http://" + normalized + "/api/docs")
				.retrieve()
				.bodyToMono(String.class)
				.map(body -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(withGatewayServer(body, normalized)))
				.onErrorResume(exception -> Mono.just(ResponseEntity.notFound().build()));
	}

	private String withGatewayServer(String body, String serviceId) {
		try {
			JsonNode root = jsonMapper.readTree(body);
			if (root instanceof ObjectNode object) {
				ArrayNode servers = jsonMapper.createArrayNode();
				ObjectNode server = jsonMapper.createObjectNode();
				server.put("url", "/" + serviceId);
				servers.add(server);
				object.set("servers", servers);
				return jsonMapper.writeValueAsString(object);
			}
		} catch (RuntimeException ignored) {
			return body;
		}
		return body;
	}
}
