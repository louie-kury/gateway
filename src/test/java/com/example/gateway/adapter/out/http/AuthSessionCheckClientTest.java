package com.example.gateway.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.gateway.application.domain.model.AccessTokenVerificationUnavailableException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException;
import com.example.gateway.application.domain.model.InvalidAccessTokenException.Reason;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

class AuthSessionCheckClientTest {

    private static final String KEY = "test-session-key";

    private HttpServer server;
    private final AtomicReference<String> receivedKey = new AtomicReference<>();
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private AuthSessionCheckClient auth(int status, String body, long delayMillis) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/auth/sessions/check", exchange -> {
            receivedKey.set(exchange.getRequestHeaders().getFirst(AuthSessionCheckClient.KEY_HEADER));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/internal/auth/sessions/check");
        return new AuthSessionCheckClient(WebClient.create(), uri, KEY);
    }

    @Test
    void activeSessionCompletesAndSendsContract() throws IOException {
        auth(200, "{\"code\":200,\"data\":{\"active\":true}}", 0).check("account-1", "session-1").block();

        assertThat(receivedKey.get()).isEqualTo(KEY);
        assertThat(receivedBody.get()).contains("\"accountId\":\"account-1\"", "\"sessionId\":\"session-1\"");
    }

    @Test
    void inactiveSessionUsesAuthReason() throws IOException {
        var client = auth(200, "{\"code\":200,\"data\":{\"active\":false,\"reason\":\"SESSION_REPLACED\"}}", 0);

        assertReason(client, Reason.SESSION_REPLACED);
    }

    @Test
    void unknownOrNonSessionReasonBecomesSessionInvalid() throws IOException {
        assertReason(auth(200, "{\"data\":{\"active\":false,\"reason\":\"ACCOUNT_WITHDRAWN\"}}", 0),
                Reason.SESSION_INVALID);
        server.stop(0);
        assertReason(auth(200, "{\"data\":{\"active\":false,\"reason\":\"INVALID\"}}", 0), Reason.SESSION_INVALID);
    }

    @Test
    void authErrorStatusesAreUnavailable() throws IOException {
        for (int status : new int[]{400, 403, 503}) {
            assertUnavailable(auth(status, "{\"code\":" + status + "}", 0));
            server.stop(0);
        }
        server = null;
    }

    @Test
    void malformedResponseIsUnavailable() throws IOException {
        assertUnavailable(auth(200, "{\"data\":{}}", 0));
        server.stop(0);
        assertUnavailable(auth(200, "not-json", 0));
    }

    @Test
    void slowResponseIsUnavailable() throws IOException {
        assertUnavailable(auth(200, "{\"data\":{\"active\":true}}", 800));
    }

    @Test
    void missingKeyIsUnavailableWithoutCall() {
        var client = new AuthSessionCheckClient(WebClient.create(), URI.create("http://127.0.0.1:1/x"), " ");

        assertUnavailable(client);
    }

    private static void assertReason(AuthSessionCheckClient client, Reason reason) {
        assertThatThrownBy(() -> client.check("account-1", "session-1").block())
                .isInstanceOfSatisfying(InvalidAccessTokenException.class,
                        error -> assertThat(error.reason()).isEqualTo(reason));
    }

    private static void assertUnavailable(AuthSessionCheckClient client) {
        assertThatThrownBy(() -> client.check("account-1", "session-1").block())
                .isInstanceOf(AccessTokenVerificationUnavailableException.class);
    }
}
