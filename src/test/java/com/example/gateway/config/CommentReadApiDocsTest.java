package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CommentReadApiDocsTest {

    @Test
    void servesPublicReadOperationsAndKeepsWriteOperationsProtected() {
        String serviceDocument = """
                {
                  "security": [{"bearerAuth": []}],
                  "paths": {
                    "/api/posts/{postUuid}/comments": {"get": {}, "post": {}},
                    "/api/comments/{commentUuid}/replies": {"get": {}},
                    "/api/comments/{commentUuid}": {"patch": {}, "delete": {}},
                    "/api/comments/{commentUuid}/like": {"put": {}, "delete": {}}
                  }
                }
                """;
        DiscoveryClient discoveryClient = mock(DiscoveryClient.class);
        when(discoveryClient.getServices()).thenReturn(List.of("comment-service"));
        WebClient.Builder webClientBuilder = WebClient.builder().exchangeFunction((ClientRequest request) ->
                Mono.just(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body(serviceDocument).build()));
        ServiceApiDocsProxyController serviceApiDocsProxyController = new ServiceApiDocsProxyController(
                webClientBuilder, new ServiceApiDocsCatalog(discoveryClient));
        ResponseEntity<String> response = serviceApiDocsProxyController.apiDocs("comment-service").block();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonMapper jsonMapper = JsonMapper.builder().build();
        JsonNode paths = jsonMapper.readTree(response.getBody()).get("paths");
        JsonNode publicSecurity = jsonMapper.readTree("[]");
        JsonNode requiredSecurity = jsonMapper.readTree("[{\"accessToken\": []}]");
        assertThat(paths.get("/api/posts/{postUuid}/comments").get("get").get("security")).isEqualTo(publicSecurity);
        assertThat(paths.get("/api/comments/{commentUuid}/replies").get("get").get("security")).isEqualTo(publicSecurity);
        assertThat(paths.get("/api/posts/{postUuid}/comments").get("post").get("security")).isEqualTo(requiredSecurity);
        assertThat(paths.get("/api/comments/{commentUuid}").get("patch").get("security")).isEqualTo(requiredSecurity);
        assertThat(paths.get("/api/comments/{commentUuid}").get("delete").get("security")).isEqualTo(requiredSecurity);
        assertThat(paths.get("/api/comments/{commentUuid}/like").get("put").get("security")).isEqualTo(requiredSecurity);
        assertThat(paths.get("/api/comments/{commentUuid}/like").get("delete").get("security")).isEqualTo(requiredSecurity);
    }
    @Test
    void servesPublicMemberReadsAndKeepsOwnProfileAndWritesProtected() {
        String serviceDocument = """
                {
                  "paths": {
                    "/api/members/me": {"get": {}},
                    "/api/members/{handle}": {"get": {}, "patch": {}},
                    "/api/members/{handle}/followers": {"get": {}},
                    "/api/members/{handle}/following": {"get": {}},
                    "/api/members/{handle}/follow-counts": {"get": {}},
                    "/api/members/{handle}/following/{targetHandle}": {"put": {}, "delete": {}}
                  }
                }
                """;
        DiscoveryClient discoveryClient = mock(DiscoveryClient.class);
        when(discoveryClient.getServices()).thenReturn(List.of("member-service"));
        WebClient.Builder webClientBuilder = WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body(serviceDocument).build()));
        ServiceApiDocsProxyController controller = new ServiceApiDocsProxyController(
                webClientBuilder, new ServiceApiDocsCatalog(discoveryClient));
        ResponseEntity<String> response = controller.apiDocs("member-service").block();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonMapper mapper = JsonMapper.builder().build();
        JsonNode paths = mapper.readTree(response.getBody()).path("paths");
        JsonNode publicSecurity = mapper.readTree("[]");
        for (String suffix : new String[] {"", "/followers", "/following", "/follow-counts"}) {
            assertThat(paths.path("/api/members/{handle}" + suffix).at("/get/security")).isEqualTo(publicSecurity);
        }
        JsonNode required = mapper.readTree("[{\"accessToken\": []}]");
        assertThat(paths.path("/api/members/me").at("/get/security")).isEqualTo(required);
        assertThat(paths.path("/api/members/{handle}").at("/patch/security")).isEqualTo(required);
        for (String method : new String[] {"put", "delete"}) {
            assertThat(paths.path("/api/members/{handle}/following/{targetHandle}").at("/" + method + "/security"))
                    .isEqualTo(required);
        }
    }
}
