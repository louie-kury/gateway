package com.example.gateway.config;

import com.example.gateway.adapter.in.web.AccessIdentityGatewayFilter;
import com.example.gateway.adapter.in.web.GatewayError;
import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 유레카에 등록된 서비스의 /api/docs를 게이트웨이가 읽어 Swagger UI에 넘긴다.
 * 이 경로는 액세스 토큰과 내부 토큰 없이 열린다. 업무 API는 열지 않는다.
 */
@RestController
public class ServiceApiDocsProxyController {

    private static final Set<String> HTTP_OPERATIONS = Set.of(
            "get", "post", "put", "patch", "delete", "head", "options", "trace");

	private final WebClient webClient;
	private final ServiceApiDocsCatalog catalog;
	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final GatewayOpenApiRewriter openApiRewriter = new GatewayOpenApiRewriter(jsonMapper);

	ServiceApiDocsProxyController(@LoadBalanced WebClient.Builder loadBalancedWebClientBuilder, ServiceApiDocsCatalog catalog) {
		this.webClient = loadBalancedWebClientBuilder.build();
		this.catalog = catalog;
	}

    @GetMapping("/{serviceId}/api/docs")
    public Mono<ResponseEntity<String>> apiDocs(@PathVariable String serviceId) {
        String normalized = serviceId.toLowerCase(Locale.ROOT);
        if (!catalog.serviceIds().contains(normalized)) {
            return Mono.just(GatewayError.API_DOCS_NOT_FOUND.response());
        }
        return webClient.get().uri("http://" + normalized + "/api/docs")
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.bodyToMono(String.class)
                                .map(body -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                                        .body(withGatewayServer(body, normalized)))
                                .defaultIfEmpty(GatewayError.API_DOCS_BAD_GATEWAY.response());
                    }
                    return response.releaseBody().thenReturn(docsError(response.statusCode()).response());
                })
                .timeout(Duration.ofSeconds(5))
                .onErrorResume(ServiceApiDocsProxyController::isTimeout,
                        error -> Mono.just(GatewayError.API_DOCS_TIMEOUT.response()))
                .onErrorResume(WebClientRequestException.class,
                        error -> Mono.just(GatewayError.API_DOCS_UNAVAILABLE.response()))
                .onErrorResume(WebClientResponseException.class,
                        error -> Mono.just(docsError(error.getStatusCode()).response()))
                .onErrorResume(IOException.class, error -> Mono.just(GatewayError.API_DOCS_BAD_GATEWAY.response()))
                .onErrorResume(DataBufferLimitException.class,
                        error -> Mono.just(GatewayError.API_DOCS_BAD_GATEWAY.response()));
    }

    private static GatewayError docsError(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> GatewayError.API_DOCS_NOT_FOUND;
            case 503 -> GatewayError.API_DOCS_UNAVAILABLE;
            case 504 -> GatewayError.API_DOCS_TIMEOUT;
            default -> GatewayError.API_DOCS_BAD_GATEWAY;
        };
    }

    private static boolean isTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof io.netty.handler.timeout.TimeoutException
                    || cause instanceof io.netty.channel.ConnectTimeoutException) {
                return true;
            }
        }
        return false;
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
				addGatewayAuthentication(object, serviceId);
				return openApiRewriter.rewrite(jsonMapper.writeValueAsString(object), "/" + serviceId);
			}
		} catch (RuntimeException ignored) {
			return body;
		}
		return body;
	}

    private void addGatewayAuthentication(ObjectNode document, String serviceId) {
        var bearer = document.withObject("components").withObject("securitySchemes")
                .putObject(GatewayOpenApiRewriter.ACCESS_TOKEN_SCHEME);
        bearer.put("type", "http");
        bearer.put("scheme", "bearer");
        bearer.put("bearerFormat", "JWT");
        bearer.put("description", "로그인 응답의 Access Token을 입력하세요. Bearer 접두사는 자동으로 붙습니다.");
        if (!(document.get("paths") instanceof ObjectNode paths)) {
            return;
        }
        for (var path : paths.properties()) {
            if (!(path.getValue() instanceof ObjectNode operations)
                    || ("member-service".equals(serviceId)
                    && ("/api/internal".equals(path.getKey()) || path.getKey().startsWith("/api/internal/")))) {
                continue;
            }
            for (var operation : operations.properties()) {
                if (!HTTP_OPERATIONS.contains(operation.getKey())
                        || !(operation.getValue() instanceof ObjectNode definition)) {
                    continue;
                }
                ArrayNode security = definition.putArray("security");
                HttpMethod method = HttpMethod.valueOf(operation.getKey().toUpperCase(Locale.ROOT));
                String gatewayPath = "/" + serviceId + path.getKey()
                        .replaceAll("\\{[^/{}]+\\}", "00000000-0000-0000-0000-000000000000");
                if (AccessIdentityGatewayFilter.requiresAccessToken(method, gatewayPath)) {
                    security.addObject().putArray(GatewayOpenApiRewriter.ACCESS_TOKEN_SCHEME);
                }
            }
        }
    }
}
