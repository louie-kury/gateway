package com.example.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.out.IssueAuthServiceTokenPort;
import com.example.gateway.application.domain.model.ServiceAuthenticationUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class GatewayAuthServiceConfigurationTest {

    private static final String KEY = "test-only-auth-service-key-not-for-production";
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(GatewayAuthServiceConfiguration.class)
            .withBean(GatewayAuthProperties.class)
            .withBean(IssueAuthServiceTokenPort.class, () -> scope -> "signed-token");

    @Test
    void missingKeyStartsButServiceAuthenticationIsUnavailable() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> application
                    .getBean(AuthenticateAuthServiceUseCase.class).authenticate(KEY, "profiles:create"))
                    .isInstanceOf(ServiceAuthenticationUnavailableException.class);
        });
    }

    @Test
    void acceptsDedicatedServiceKey() {
        context.withPropertyValues("gateway.auth-service.key=" + KEY).run(application -> {
            assertThat(application).hasNotFailed();
            assertThat(application.getBean(AuthenticateAuthServiceUseCase.class).authenticate(KEY, "profiles:create"))
                    .isEqualTo("signed-token");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "key with spaces must never be accepted here",
            "key,with,commas,must,never,be,accepted,here", "한글키는사용하지않습니다충분히긴문자열"})
    void rejectsMalformedKeys(String key) {
        context.withPropertyValues("gateway.auth-service.key=" + key)
                .run(application -> assertThat(application).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"bff", "internal"})
    void rejectsKeyReuse(String kind) {
        context.withBean(GatewayAuthProperties.class, () -> {
            var auth = new GatewayAuthProperties();
            if (kind.equals("internal")) {
                auth.setInternalTokenSecret(KEY);
            }
            return auth;
        }).withPropertyValues("gateway.auth-service.key=" + KEY,
                "gateway.bff.internal-key=" + (kind.equals("bff") ? KEY : "different"))
                .run(application -> assertThat(application).hasFailed());
    }
}
