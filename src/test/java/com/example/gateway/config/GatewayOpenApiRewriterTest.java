package com.example.gateway.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayOpenApiRewriterTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final GatewayOpenApiRewriter rewriter = new GatewayOpenApiRewriter(jsonMapper);

	@Test
	void bearerSchemesAndIdentityHeadersShareOneAccessToken() throws Exception {
		String spec = """
				{
				  "openapi": "3.0.1",
				  "servers": [{ "url": "http://localhost:54321" }],
				  "security": [{ "bearerAuth": [] }],
				  "paths": {
				    "/api/auth/login": {
				      "post": {
				        "security": [],
				        "parameters": [{ "name": "page", "in": "query", "schema": { "type": "integer" } }]
				      }
				    },
				    "/api/pets": {
				      "get": {
				        "security": [{ "bearerAuth": [] }]
				      }
				    },
				    "/api/profiles/me": {
				      "parameters": [{ "$ref": "#/components/parameters/AccountId" }],
				      "get": {
				        "parameters": [{ "name": "X-Account-Id", "in": "header", "schema": { "type": "string" } }]
				      }
				    }
				  },
				  "components": {
				    "securitySchemes": {
				      "bearerAuth": { "type": "http", "scheme": "bearer", "bearerFormat": "JWT" }
				    },
				    "parameters": {
				      "AccountId": { "name": "X-Account-Id", "in": "header", "schema": { "type": "string" } }
				    }
				  }
				}
				""";

		JsonNode rewritten = jsonMapper.readTree(rewriter.rewrite(spec, "/pet-service"));

		assertThat(rewritten.at("/servers/0/url").asString()).isEqualTo("/pet-service");
		assertThat(rewritten.at("/security/0/accessToken").isArray()).isTrue();
		assertThat(rewritten.at("/security/0/bearerAuth").isMissingNode()).isTrue();

		JsonNode login = rewritten.at("/paths/~1api~1auth~1login/post");
		assertThat(login.get("security").isEmpty()).isTrue();
		assertThat(login.at("/parameters/0/name").asString()).isEqualTo("page");

		assertThat(rewritten.at("/paths/~1api~1pets/get/security/0/accessToken").isArray()).isTrue();
		assertThat(rewritten.at("/paths/~1api~1pets/get/security/0/bearerAuth").isMissingNode()).isTrue();

		JsonNode profile = rewritten.at("/paths/~1api~1profiles~1me");
		assertThat(profile.has("parameters")).isFalse();
		assertThat(profile.at("/get/parameters").isMissingNode()).isTrue();
		assertThat(profile.at("/get/security/0/accessToken").isArray()).isTrue();
		assertThat(rewritten.at("/components/securitySchemes/accessToken/scheme").asString()).isEqualTo("bearer");
		assertThat(rewritten.at("/components/securitySchemes/bearerAuth").isMissingNode()).isTrue();
	}
}
