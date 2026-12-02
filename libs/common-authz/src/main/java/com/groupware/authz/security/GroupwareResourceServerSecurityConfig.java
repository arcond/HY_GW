package com.groupware.authz.security;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * [3계층 도메인 서비스 기본 보안 체인]
 * - 모든 요청은 Keycloak이 발급한 Bearer JWT(서명·만료·발급자 검증)가 있어야 한다.
 * - 필요한 설정: spring.security.oauth2.resourceserver.jwt.issuer-uri (또는 jwk-set-uri)
 * - BFF처럼 자체 로그인 체인을 쓰는 앱은 groupware.security.mode=bff 로 이 구성을 끈다.
 */
@Configuration
@ConditionalOnProperty(name = "groupware.security.mode", havingValue = "resource-server", matchIfMissing = true)
public class GroupwareResourceServerSecurityConfig {

    @Bean
    public SecurityFilterChain groupwareResourceServerChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(a -> a
                .requestMatchers("/actuator/health").permitAll()
                .anyRequest().authenticated())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.disable()) // 쿠키 없이 Bearer 토큰만 받으므로 CSRF 대상 아님
            .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
