package com.example.gateway.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class BffLoginGatewayFilterTest {

    private static final String KEY = "test-only-bff-key-not-for-production-use-32bytes";
    private static final String PATH = "/auth-service/api/auth/login";
    private final BffLoginGatewayFilter filter = new BffLoginGatewayFilter(
            KEY, List.of("192.0.2.10", "2001:db8::10"));

    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.99", "2001:db8::99"})
    void directLoginUsesTheActualRemotePeerAndDiscardsSpoofedHeaders(String peer) {
        var direct = new BffLoginGatewayFilter(null, List.of(), BffLoginGatewayFilter.LoginMode.DIRECT);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post(PATH)
                .remoteAddress(new InetSocketAddress(peer, 41234))
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, "forged", "duplicate")
                .header(BffLoginGatewayFilter.CLIENT_IP_HEADER, "198.51.100.42", "198.51.100.43")
                .header("X-Forwarded-For", "198.51.100.44")
                .header("Forwarded", "for=198.51.100.45")
                .body("credentials"));
        var forwarded = new AtomicReference<ServerWebExchange>();
        direct.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();
        var request = forwarded.get().getRequest();
        assertThat(request.getHeaders().get(BffLoginGatewayFilter.CLIENT_IP_HEADER))
                .containsExactly(exchange.getRequest().getRemoteAddress().getAddress().getHostAddress());
        assertThat(request.getHeaders().get(BffLoginGatewayFilter.BFF_KEY_HEADER)).isNull();
        assertThat(request.getURI()).isEqualTo(exchange.getRequest().getURI());
        assertThat(request.getMethod()).isEqualTo(HttpMethod.POST);
        StepVerifier.create(org.springframework.core.io.buffer.DataBufferUtils.join(request.getBody()))
                .assertNext(buffer -> {
                    assertThat(buffer.toString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("credentials");
                    org.springframework.core.io.buffer.DataBufferUtils.release(buffer);
                }).verifyComplete();
    }

    @Test
    void directLoginStillRejectsMissingPeerAndNonCanonicalPaths() {
        var direct = new BffLoginGatewayFilter(null, List.of(), BffLoginGatewayFilter.LoginMode.DIRECT);
        for (var request : List.of(MockServerHttpRequest.post(PATH),
                MockServerHttpRequest.post(PATH + "/").remoteAddress(new InetSocketAddress("192.0.2.99", 41234)),
                MockServerHttpRequest.post(PATH)
                        .remoteAddress(InetSocketAddress.createUnresolved("client.invalid", 41234)))) {
            var exchange = MockServerWebExchange.from(request);
            direct.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"198.51.100.42", "2001:db8::42", "2001:0db8:0:0:0:0:0:42", "::ffff:192.0.2.42"})
    void forwardsOneValidatedIpAndRemovesTheBffKey(String ip) {
        var exchange = MockServerWebExchange.from(login(KEY, ip).body("payload"));
        var forwarded = new AtomicReference<ServerWebExchange>();

        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        var request = forwarded.get().getRequest();
        assertThat(request.getHeaders().get(BffLoginGatewayFilter.CLIENT_IP_HEADER)).containsExactly(ip);
        assertThat(request.getHeaders().get(BffLoginGatewayFilter.BFF_KEY_HEADER)).isNull();
        assertThat(request.getURI()).isEqualTo(exchange.getRequest().getURI());
        assertThat(request.getMethod()).isEqualTo(HttpMethod.POST);
    }

    @Test
    void acceptsAnIpv6Peer() {
        var exchange = MockServerWebExchange.from(login()
                .remoteAddress(new InetSocketAddress("2001:db8::10", 41234)));
        var forwarded = new AtomicReference<ServerWebExchange>();
        filter.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();
        assertThat(forwarded.get()).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "example.invalid", "127.1", "2130706433", "0x7f000001", "1.2.3.999",
            "192.0.2.1:8080", "[2001:db8::1]", "[::1]:8080", "fe80::1%eth0", "192.0.2.1/32", "::1/128",
            "192.0.2.1,198.51.100.1", " 192.0.2.1", "192.0.2.1 "})
    void rejectsInvalidIpLiterals(String ip) {
        rejects(login(KEY, ip), HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {BffLoginGatewayFilter.BFF_KEY_HEADER, BffLoginGatewayFilter.CLIENT_IP_HEADER})
    void rejectsMissingHeaders(String header) {
        rejects(header.equals(BffLoginGatewayFilter.BFF_KEY_HEADER)
                ? login(null, "198.51.100.42") : login(KEY, null), HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {BffLoginGatewayFilter.BFF_KEY_HEADER, BffLoginGatewayFilter.CLIENT_IP_HEADER})
    void rejectsDuplicateHeadersEvenWhenValuesMatch(String header) {
        rejects(login().header(header, header.equals(BffLoginGatewayFilter.BFF_KEY_HEADER)
                ? KEY : "198.51.100.42"), HttpStatus.FORBIDDEN);
    }

    @Test
    void rejectsWrongKey() {
        rejects(login("wrong", "198.51.100.42"), HttpStatus.FORBIDDEN);
    }

    @Test
    void forwardedHeadersCannotAuthorizeAnUntrustedPeer() {
        rejects(login().remoteAddress(new InetSocketAddress("192.0.2.99", 41234))
                .header("X-Forwarded-For", "192.0.2.10")
                .header("Forwarded", "for=192.0.2.10;proto=https"), HttpStatus.FORBIDDEN);
    }

    @Test
    void rejectsMissingOrUnresolvedPeer() {
        rejects(login().remoteAddress(null), HttpStatus.FORBIDDEN);
        rejects(login().remoteAddress(InetSocketAddress.createUnresolved("bff.invalid", 41234)), HttpStatus.FORBIDDEN);
    }

    @Test
    void missingClientIpIsNotReplacedByThePeerOrForwardedHeaders() {
        rejects(login(KEY, null)
                .header("X-Forwarded-For", "198.51.100.42"), HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth-service/api/auth/%6cogin", "/auth-service/api/auth/login;ignored=1",
            "/%61uth-service/api/auth/login", "/auth-service/api/auth/unused/../login",
            "/auth-service/api/auth/%2e/login", "/auth-service/api/auth/login/",
            "/auth-service/api/auth//login", "/auth-service/api/auth/unused/..;ignored=1/login"})
    void rejectsNonCanonicalLoginPaths(String path) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.POST, URI.create(path)));
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @CsvSource({"POST, /auth-service/api/auth/sign-up", "GET, /auth-service/api/auth/login",
            "POST, /member-service/api/auth/login", "GET, /board-service/api/boards"})
    void doesNotRequireBffAuthenticationForOtherRequests(String method, String path) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.valueOf(method), path)
                .header(BffLoginGatewayFilter.BFF_KEY_HEADER, KEY));
        var unconfigured = new BffLoginGatewayFilter(null, List.of());
        var forwarded = new AtomicReference<ServerWebExchange>();
        unconfigured.filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();
        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getRequest().getHeaders().get(BffLoginGatewayFilter.BFF_KEY_HEADER)).isNull();
    }

    @Test
    void unconfiguredBffRejectsOnlyLoginWith503() {
        for (var unconfigured : List.of(new BffLoginGatewayFilter(null, List.of("192.0.2.10")),
                new BffLoginGatewayFilter(KEY, List.of()))) {
            var exchange = MockServerWebExchange.from(login());
            unconfigured.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo(
                    "{\"code\":\"SERVICE_AUTH_UNAVAILABLE\","
                            + "\"message\":\"서비스 인증 설정이 준비되지 않아 요청을 처리할 수 없습니다.\"}");
        }
    }

    @Test
    void preservesDownstreamErrors() {
        var exchange = MockServerWebExchange.from(login());
        StepVerifier.create(filter.filter(exchange, next -> Mono.error(new IllegalStateException("downstream"))))
                .expectError(IllegalStateException.class).verify();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    private MockServerHttpRequest.BodyBuilder login() {
        return login(KEY, "198.51.100.42");
    }

    private MockServerHttpRequest.BodyBuilder login(String key, String ip) {
        var request = MockServerHttpRequest.post(PATH + "?source=bff")
                .remoteAddress(new InetSocketAddress("192.0.2.10", 41234));
        if (key != null) {
            request.header(BffLoginGatewayFilter.BFF_KEY_HEADER, key);
        }
        if (ip != null) {
            request.header(BffLoginGatewayFilter.CLIENT_IP_HEADER, ip);
        }
        return request;
    }

    private void rejects(MockServerHttpRequest.BodyBuilder request, HttpStatus status) {
        var exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
        assertThat(exchange.getResponse().getHeaders().getContentType())
                .isEqualTo(org.springframework.http.MediaType.APPLICATION_JSON);
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"code\":").contains("\"message\":")
                .doesNotContain(KEY, "192.0.2.10", "198.51.100.42");
    }

    @Test
    void explainsRejectedBffCredentialsWithoutExposingTheirValues() {
        var exchange = MockServerWebExchange.from(login("wrong", "198.51.100.42"));
        filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo(
                "{\"code\":\"BFF_ACCESS_DENIED\","
                        + "\"message\":\"허용된 로그인 요청이 아닙니다. 서비스 관리자에게 문의해 주세요.\"}");
    }
}
