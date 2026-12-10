package com.example.gateway.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 각 서비스 문서의 인증을 게이트웨이 액세스 토큰 하나로 맞춘다.
 * Swagger UI에서 한 번 인증하면 다른 서비스의 인증 API에도 같은 토큰이 붙는다.
 */
final class GatewayOpenApiRewriter {

	static final String ACCESS_TOKEN_SCHEME = "accessToken";

	private static final Set<String> METHODS = Set.of(
			"get", "post", "put", "patch", "delete", "head", "options", "trace");
	private static final Set<String> IDENTITY_HEADERS = Set.of(
			"x-account-id", "x-user-id", "x-user-uuid", "x-internal-token", "authorization");

	private final JsonMapper jsonMapper;

	GatewayOpenApiRewriter(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	String rewrite(String body, String gatewayServerUrl) {
		try {
			JsonNode root = jsonMapper.readTree(body);
			if (!(root instanceof ObjectNode document)) {
				return body;
			}
			replaceServer(document, gatewayServerUrl);
			Set<String> bearerSchemes = bearerSchemeNames(document);
			JsonNode paths = document.get("paths");
			if (paths instanceof ObjectNode pathItems) {
				pathItems.properties().forEach(entry -> rewritePath(document, entry.getValue()));
			}
			renameBearerRequirements(document, bearerSchemes);
			if (paths instanceof ObjectNode pathItems) {
				pathItems.properties().forEach(entry -> renameBearerOnOperations(entry.getValue(), bearerSchemes));
			}
			addAccessTokenScheme(document);
			removeReplacedBearerSchemes(document, bearerSchemes);
			return jsonMapper.writeValueAsString(document);
		} catch (RuntimeException exception) {
			return body;
		}
	}

	private void replaceServer(ObjectNode document, String gatewayServerUrl) {
		ArrayNode servers = jsonMapper.createArrayNode();
		ObjectNode server = jsonMapper.createObjectNode();
		server.put("url", gatewayServerUrl);
		server.put("description", "게이트웨이. 액세스 토큰을 계정 헤더로 바꿔 서비스에 전달한다.");
		servers.add(server);
		document.set("servers", servers);
	}

	private Set<String> bearerSchemeNames(ObjectNode document) {
		Set<String> names = new HashSet<>();
		names.add("bearerAuth");
		JsonNode schemes = document.path("components").path("securitySchemes");
		if (schemes instanceof ObjectNode objects) {
			objects.properties().forEach(entry -> {
				if (isHttpBearer(entry.getValue())) {
					names.add(entry.getKey());
				}
			});
		}
		names.remove(ACCESS_TOKEN_SCHEME);
		return names;
	}

	private boolean isHttpBearer(JsonNode scheme) {
		return scheme != null
				&& scheme.isObject()
				&& "http".equalsIgnoreCase(text(scheme, "type"))
				&& "bearer".equalsIgnoreCase(text(scheme, "scheme"));
	}

	private void rewritePath(ObjectNode document, JsonNode pathItem) {
		if (!(pathItem instanceof ObjectNode path)) {
			return;
		}
		boolean pathNeedsToken = removeIdentityParameters(document, path);
		path.properties().forEach(entry -> {
			if (!METHODS.contains(entry.getKey()) || !(entry.getValue() instanceof ObjectNode operation)) {
				return;
			}
			boolean operationNeedsToken = removeIdentityParameters(document, operation);
			if (pathNeedsToken || operationNeedsToken) {
				requireAccessToken(operation);
			}
		});
	}

	private void renameBearerOnOperations(JsonNode pathItem, Set<String> bearerSchemes) {
		if (!(pathItem instanceof ObjectNode path)) {
			return;
		}
		path.properties().forEach(entry -> {
			if (METHODS.contains(entry.getKey()) && entry.getValue() instanceof ObjectNode operation) {
				renameBearerRequirements(operation, bearerSchemes);
			}
		});
	}

	private boolean removeIdentityParameters(ObjectNode document, ObjectNode node) {
		JsonNode parameters = node.get("parameters");
		if (!(parameters instanceof ArrayNode originals) || originals.isEmpty()) {
			return false;
		}
		ArrayNode kept = jsonMapper.createArrayNode();
		boolean removed = false;
		for (JsonNode parameter : originals) {
			if (isIdentityHeader(document, parameter)) {
				removed = true;
			} else {
				kept.add(parameter);
			}
		}
		if (kept.isEmpty()) {
			node.remove("parameters");
		} else {
			node.set("parameters", kept);
		}
		return removed;
	}

	private boolean isIdentityHeader(ObjectNode document, JsonNode parameter) {
		JsonNode resolved = resolve(document, parameter);
		if (resolved == null || !resolved.isObject()) {
			return false;
		}
		if (!"header".equalsIgnoreCase(text(resolved, "in"))) {
			return false;
		}
		String name = text(resolved, "name");
		return name != null && IDENTITY_HEADERS.contains(name.toLowerCase(Locale.ROOT));
	}

	private JsonNode resolve(ObjectNode document, JsonNode parameter) {
		String ref = text(parameter, "$ref");
		if (ref == null || !ref.startsWith("#/")) {
			return parameter;
		}
		JsonNode current = document;
		for (String token : ref.substring(2).split("/")) {
			if (current == null) {
				return null;
			}
			current = current.get(token.replace("~1", "/").replace("~0", "~"));
		}
		return current;
	}

	private void requireAccessToken(ObjectNode operation) {
		ArrayNode security = operation.withArray("security");
		for (JsonNode requirement : security) {
			if (requirement.has(ACCESS_TOKEN_SCHEME)) {
				return;
			}
		}
		ObjectNode requirement = security.addObject();
		requirement.putArray(ACCESS_TOKEN_SCHEME);
	}

	private void renameBearerRequirements(ObjectNode node, Set<String> bearerSchemes) {
		JsonNode security = node.get("security");
		if (!(security instanceof ArrayNode requirements)) {
			return;
		}
		for (JsonNode requirement : requirements) {
			if (!(requirement instanceof ObjectNode object)) {
				continue;
			}
			for (String name : bearerSchemes) {
				if (!object.has(name)) {
					continue;
				}
				JsonNode scopes = object.remove(name);
				if (!object.has(ACCESS_TOKEN_SCHEME)) {
					object.set(ACCESS_TOKEN_SCHEME, scopes == null ? jsonMapper.createArrayNode() : scopes);
				}
			}
		}
	}

	private void addAccessTokenScheme(ObjectNode document) {
		ObjectNode components = document.withObject("components");
		ObjectNode schemes = components.withObject("securitySchemes");
		ObjectNode scheme = schemes.putObject(ACCESS_TOKEN_SCHEME);
		scheme.put("type", "http");
		scheme.put("scheme", "bearer");
		scheme.put("bearerFormat", "JWT");
		scheme.put("description", "로그인 응답의 accessToken. Bearer 없이 값만 넣는다.");
	}

	private void removeReplacedBearerSchemes(ObjectNode document, Set<String> bearerSchemes) {
		JsonNode schemes = document.path("components").path("securitySchemes");
		if (!(schemes instanceof ObjectNode objects)) {
			return;
		}
		for (String name : bearerSchemes) {
			objects.remove(name);
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || value.isNull()) {
			return null;
		}
		String text = value.asString();
		return text == null || text.isBlank() ? null : text;
	}
}
