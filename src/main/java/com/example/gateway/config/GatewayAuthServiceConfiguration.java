package com.example.gateway.config;

import com.example.gateway.application.domain.service.AuthenticateAuthService;
import com.example.gateway.application.port.in.AuthenticateAuthServiceUseCase;
import com.example.gateway.application.port.out.IssueAuthServiceTokenPort;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({GatewayAuthServiceProperties.class, GatewayBffProperties.class})
public class GatewayAuthServiceConfiguration {

    @Bean
    AuthenticateAuthServiceUseCase authenticateAuthServiceUseCase(GatewayAuthServiceProperties properties,
            GatewayAuthProperties auth, GatewayBffProperties bff, IssueAuthServiceTokenPort issuer) {
        String key = properties.getKey();
        if (key != null && !key.isEmpty()) {
            if (key.getBytes(StandardCharsets.UTF_8).length < 32
                    || key.chars().anyMatch(character -> character <= 32 || character >= 127 || character == ',')) {
                throw new IllegalStateException("Auth 서비스 키는 공백·쉼표 없는 ASCII 32바이트 이상이어야 합니다.");
            }
            if (key.equals(auth.getInternalTokenSecret()) || key.equals(bff.getInternalKey())) {
                throw new IllegalStateException("Auth 서비스 키는 BFF 키·내부 JWT 서명 키와 달라야 합니다.");
            }
        }
        return new AuthenticateAuthService(key, issuer);
    }
}
