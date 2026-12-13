package com.example.gateway.config;

import com.example.gateway.adapter.in.web.BffLoginGatewayFilter;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewayBffProperties.class)
public class GatewayBffConfiguration {

    @Bean
    BffLoginGatewayFilter bffLoginGatewayFilter(GatewayBffProperties properties, GatewayAuthProperties auth,
            Environment environment,
            @Value("${server.forward-headers-strategy:none}") String forwardHeadersStrategy) {
        var mode = properties.getLoginMode();
        boolean development = environment.acceptsProfiles(Profiles.of("local", "dev", "docker"))
                && !environment.acceptsProfiles(Profiles.of("prod", "production"));
        // 개발 PC compose는 프로필이 docker이고 로그인 모드는 bff, 키·피어는 비어 있다.
        // 그 조합이면 재배포 때마다 로그인이 503으로 돌아간다. local·dev·docker에서는 직접 로그인으로 본다.
        if (development && !bffReady(properties)) {
            mode = BffLoginGatewayFilter.LoginMode.DIRECT;
        }
        if (mode == null || (mode == BffLoginGatewayFilter.LoginMode.DIRECT && !development)) {
            throw new IllegalStateException("직접 로그인은 local·dev·docker 프로필에서만 사용할 수 있습니다.");
        }
        if (!"none".equalsIgnoreCase(forwardHeadersStrategy)) {
            throw new IllegalStateException("BFF 피어 검증에는 server.forward-headers-strategy=none이 필요합니다.");
        }
        String key = properties.getInternalKey();
        if (key != null && !key.isBlank()) {
            if (key.getBytes(StandardCharsets.UTF_8).length < 32
                    || key.chars().anyMatch(character -> character <= 32 || character >= 127 || character == ',')) {
                throw new IllegalStateException("BFF 전용 비밀값은 공백·쉼표 없는 ASCII 32바이트 이상이어야 합니다.");
            }
            if (key.equals(auth.getInternalTokenSecret())) {
                throw new IllegalStateException("BFF 전용 비밀값과 업무 서비스 내부 토큰 키는 달라야 합니다.");
            }
            if (key.equals(auth.getSessionCheckKey())) {
                throw new IllegalStateException("BFF 전용 비밀값과 Auth 내부 키는 달라야 합니다.");
            }
        }
        return new BffLoginGatewayFilter(key, properties.getAllowedPeers(), mode, auth.getSessionCheckKey());
    }

    private static boolean bffReady(GatewayBffProperties properties) {
        String key = properties.getInternalKey();
        return key != null && !key.isBlank() && !properties.getAllowedPeers().isEmpty();
    }
}
