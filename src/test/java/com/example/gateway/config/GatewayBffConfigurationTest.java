package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.adapter.in.web.BffLoginGatewayFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class GatewayBffConfigurationTest {

    private static final String KEY = "test-only-bff-key-not-for-production-use-32bytes";
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(GatewayBffConfiguration.class)
            .withBean(GatewayAuthProperties.class);

    @ParameterizedTest
    @ValueSource(strings = {"local", "dev", "docker"})
    void directLoginCanStartWithoutBffSecretsInDevelopment(String profile) {
        context.withPropertyValues("spring.profiles.active=" + profile, "gateway.bff.login-mode=direct")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    var exchange = MockServerWebExchange.from(MockServerHttpRequest
                            .post("/auth-service/api/auth/login")
                            .remoteAddress(new java.net.InetSocketAddress("192.0.2.99", 41234)));
                    application.getBean(BffLoginGatewayFilter.class).filter(exchange, next -> {
                        next.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
                        return Mono.empty();
                    }).block();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "test", "prod", "production", "local,prod", "dev,production", "docker,prod"})
    void directLoginCannotBeEnabledOutsideDevelopmentOrAlongsideProduction(String profile) {
        context.withPropertyValues("spring.profiles.active=" + profile, "gateway.bff.login-mode=direct")
                .run(application -> assertThat(application).hasFailed());
    }

    @Test
    void rejectsUnknownLoginModeInsteadOfDisablingBffChecks() {
        context.withPropertyValues("spring.profiles.active=local", "gateway.bff.login-mode=unknown")
                .run(application -> assertThat(application).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "dev", "docker"})
    void developmentWithoutBffSecretsUsesDirectLogin(String profile) {
        context.withPropertyValues("spring.profiles.active=" + profile, "gateway.bff.login-mode=bff")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    var exchange = MockServerWebExchange.from(MockServerHttpRequest
                            .post("/auth-service/api/auth/login")
                            .remoteAddress(new java.net.InetSocketAddress("203.0.113.8", 41234)));
                    application.getBean(BffLoginGatewayFilter.class).filter(exchange, next -> {
                        next.getResponse().setStatusCode(HttpStatus.NO_CONTENT);
                        return Mono.empty();
                    }).block();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
                });
    }

    @Test
    void productionWithoutBffSecretsKeepsLoginUnavailable() {
        context.withPropertyValues("spring.profiles.active=prod", "gateway.bff.login-mode=bff")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    var exchange = MockServerWebExchange.from(
                            MockServerHttpRequest.post("/auth-service/api/auth/login"));
                    application.getBean(BffLoginGatewayFilter.class)
                            .filter(exchange, next -> Mono.error(new AssertionError("must not forward")))
                            .block();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });
    }

    @Test
    void missingBffConfigurationStartsButLoginIsUnavailable() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            var filter = application.getBean(BffLoginGatewayFilter.class);
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/auth-service/api/auth/login"));
            filter.filter(exchange, next -> Mono.error(new AssertionError("must not forward"))).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        });
    }

    @Test
    void acceptsDedicatedKeyAndExactIpPeers() {
        context.withPropertyValues("gateway.bff.internal-key=" + KEY,
                "gateway.bff.allowed-peers=192.0.2.10,2001:db8::10", "server.forward-headers-strategy=none")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    assertThat(application.getBean(BffLoginGatewayFilter.class).getOrder()).isLessThan(-100);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"bff.invalid", "192.0.2.0/24", "0.0.0.0/0", "::/0", "[::1]", "fe80::1%eth0"})
    void rejectsInvalidPeerConfiguration(String peer) {
        context.withPropertyValues("gateway.bff.internal-key=" + KEY, "gateway.bff.allowed-peers=" + peer)
                .run(application -> assertThat(application).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "invalid key with spaces over thirty two bytes",
            "invalid,key,over,thirty,two,bytes,long"})
    void rejectsUnusableKeys(String key) {
        context.withPropertyValues("gateway.bff.internal-key=" + key, "gateway.bff.allowed-peers=192.0.2.10")
                .run(application -> assertThat(application).hasFailed());
    }

    @Test
    void rejectsReuseOfTheInternalTokenSecret() {
        context.withBean(GatewayAuthProperties.class, () -> {
            var properties = new GatewayAuthProperties();
            properties.setInternalTokenSecret(KEY);
            return properties;
        }).withPropertyValues("gateway.bff.internal-key=" + KEY, "gateway.bff.allowed-peers=192.0.2.10")
                .run(application -> assertThat(application).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"framework", "native"})
    void rejectsForwardedAddressRewriting(String strategy) {
        context.withPropertyValues("server.forward-headers-strategy=" + strategy)
                .run(application -> assertThat(application).hasFailed());
    }
}
