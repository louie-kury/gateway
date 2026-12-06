package com.example.gateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.core.io.buffer.DataBufferLimitException;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.net.ConnectException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;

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
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
		assertThat(response.getBody()).isEqualTo(
                "{\"code\":\"API_DOCS_NOT_FOUND\",\"message\":\"요청한 서비스의 API 문서를 찾을 수 없습니다.\"}");
	}

    @ParameterizedTest
    @CsvSource({"302, 502, API_DOCS_BAD_GATEWAY", "401, 502, API_DOCS_BAD_GATEWAY",
            "403, 502, API_DOCS_BAD_GATEWAY", "404, 404, API_DOCS_NOT_FOUND",
            "500, 502, API_DOCS_BAD_GATEWAY", "503, 503, API_DOCS_UNAVAILABLE",
            "504, 504, API_DOCS_TIMEOUT"})
    void distinguishesUpstreamErrorsWithoutExposingTheirBody(int upstream, int expected, String code) {
        var client = WebClient.builder().exchangeFunction(request -> Mono.just(
                ClientResponse.create(HttpStatus.valueOf(upstream)).body("sensitive-upstream-detail").build()));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        assertThat(response.getStatusCode().value()).isEqualTo(expected);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).contains("\"code\":\"" + code + "\"", "\"message\":")
                .doesNotContain("sensitive-upstream-detail");
    }

    @Test
    void doesNotFetchUnknownServices() {
        var client = WebClient.builder().exchangeFunction(request -> {
            throw new AssertionError("must not fetch unknown services");
        });
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("missing-service").block();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).contains("\"code\":\"API_DOCS_NOT_FOUND\"");
    }

    @ParameterizedTest
    @CsvSource({"connection, 503, API_DOCS_UNAVAILABLE", "read-timeout, 504, API_DOCS_TIMEOUT",
            "connect-timeout, 504, API_DOCS_TIMEOUT", "body-limit, 502, API_DOCS_BAD_GATEWAY"})
    void distinguishesTransportAndBodyFailures(String problem, int expected, String code) {
        Throwable cause = switch (problem) {
            case "read-timeout" -> io.netty.handler.timeout.ReadTimeoutException.INSTANCE;
            case "connect-timeout" -> new io.netty.channel.ConnectTimeoutException("test timeout");
            default -> new ConnectException("test connection");
        };
        Throwable error = problem.equals("body-limit") ? new DataBufferLimitException("test limit")
                : new WebClientRequestException(cause, HttpMethod.GET, URI.create("http://auth-service/api/docs"),
                        HttpHeaders.EMPTY);
        var client = WebClient.builder().exchangeFunction(request -> Mono.error(error));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        assertThat(response.getStatusCode().value()).isEqualTo(expected);
        assertThat(response.getBody()).contains("\"code\":\"" + code + "\"");
    }

    @Test
    void timesOutAStalledLookupAfterFiveSeconds() {
        var client = WebClient.builder().exchangeFunction(request -> Mono.never());
        var controller = new ServiceApiDocsProxyController(client, catalog("auth-service"));
        StepVerifier.withVirtualTime(() -> controller.apiDocs("auth-service"))
                .thenAwait(Duration.ofSeconds(5))
                .assertNext(response -> {
                    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
                    assertThat(response.getBody()).contains("\"code\":\"API_DOCS_TIMEOUT\"");
                }).verifyComplete();
    }

    @ParameterizedTest
    @CsvSource({"read-timeout, 504, API_DOCS_TIMEOUT", "connection-closed, 502, API_DOCS_BAD_GATEWAY"})
    void classifiesFailuresWhileReadingAnAlreadyStartedResponse(String problem, int expected, String code) {
        Throwable error = problem.equals("read-timeout")
                ? io.netty.handler.timeout.ReadTimeoutException.INSTANCE : new IOException("test closed body");
        var client = WebClient.builder().exchangeFunction(request -> Mono.just(
                ClientResponse.create(HttpStatus.OK).body(Flux.error(error)).build()));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        assertThat(response.getStatusCode().value()).isEqualTo(expected);
        assertThat(response.getBody()).contains("\"code\":\"" + code + "\"");
    }

    @Test
    void rejectsAnEmptySuccessfulResponse() {
        var client = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).build()));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void preservesTheExistingFallbackForUnparseableDocuments() {
        var client = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).body("original-body").build()));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo("original-body");
    }

    @Test
    void doesNotHideUnexpectedErrorsAsDocumentAbsence() {
        var cause = new IllegalStateException("test programming error");
        var client = WebClient.builder().exchangeFunction(request -> Mono.error(cause));
        StepVerifier.create(new ServiceApiDocsProxyController(client, catalog("auth-service")).apiDocs("auth-service"))
                .expectErrorMatches(error -> error == cause).verify();
    }

    @Test
    void addsBearerOnlyToProtectedOperationsAndPreservesInternalServiceCredentials() {
        String spec = """
                {"openapi":"3.0.1","components":{"securitySchemes":{
                  "serviceKey":{"type":"apiKey","in":"header","name":"X-Auth-Service-Key"}
                }},"paths":{
                  "/api/members/me":{"get":{"parameters":[{"name":"example","in":"query"}]}},
                  "/api/internal/profiles/{accountId}":{"post":{"security":[{"serviceKey":[]}]}}
                }}
                """;
        var client = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).body(spec).build()));
        var response = new ServiceApiDocsProxyController(client, catalog("member-service"))
                .apiDocs("member-service").block();
        var document = JsonMapper.builder().build().readTree(response.getBody());
        assertThat(document.at("/components/securitySchemes/gatewayBearer/scheme").asString()).isEqualTo("bearer");
        assertThat(document.at("/components/securitySchemes/serviceKey/name").asString()).isEqualTo("X-Auth-Service-Key");
        assertThat(document.at("/paths/~1api~1members~1me/get/security/0/gatewayBearer").isArray()).isTrue();
        assertThat(document.at("/paths/~1api~1members~1me/get/parameters/0/name").asString()).isEqualTo("example");
        assertThat(document.at("/paths/~1api~1internal~1profiles~1{accountId}/post/security/0/serviceKey").isArray())
                .isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "board-service, get, /api/posts, false",
            "board-service, get, /api/posts/42, false",
            "board-service, get, /api/posts/{postId}, false",
            "board-service, get, /api/posts/{postUuid}, false",
            "board-service, patch, /api/posts/{postId}, true",
            "board-service, delete, /api/posts/{postId}, true",
            "board-service, get, /api/posts/{postId}/comments, true",
            "member-service, get, /api/posts/{postId}, true"
    })
    void documentsPublicPostPathsWithoutRemovingProtectionFromOtherOperations(
            String serviceId, String method, String path, boolean protectedOperation) {
        String spec = """
                {"openapi":"3.0.1","security":[{"oldBearer":[]}],"paths":{"%s":{"%s":{}}}}
                """.formatted(path, method);
        var client = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).body(spec).build()));
        var response = new ServiceApiDocsProxyController(client, catalog(serviceId)).apiDocs(serviceId).block();
        var document = JsonMapper.builder().build().readTree(response.getBody());
        var security = document.get("paths").get(path).get(method).get("security");
        assertThat(security.isArray()).isTrue();
        assertThat(security.size()).isEqualTo(protectedOperation ? 1 : 0);
        if (protectedOperation) {
            assertThat(security.get(0).get("gatewayBearer").isArray()).isTrue();
        }
    }

    @Test
    void publicLoginDoesNotInheritTheServiceDocumentsBearerRequirement() {
        String spec = """
                {"openapi":"3.0.1","security":[{"oldBearer":[]}],"paths":{
                  "/api/auth/login":{"post":{}}, "/api/auth/signup/email/code":{"post":{}}
                }}
                """;
        var client = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).body(spec).build()));
        var response = new ServiceApiDocsProxyController(client, catalog("auth-service"))
                .apiDocs("auth-service").block();
        var document = JsonMapper.builder().build().readTree(response.getBody());
        assertThat(document.at("/paths/~1api~1auth~1login/post/security").isEmpty()).isTrue();
        assertThat(document.at("/paths/~1api~1auth~1signup~1email~1code/post/security").isEmpty()).isTrue();
    }

	private static ServiceApiDocsCatalog catalog(String serviceId) {
		var discovery = mock(DiscoveryClient.class);
		when(discovery.getServices()).thenReturn(List.of(serviceId));
		return new ServiceApiDocsCatalog(discovery);
	}
}
