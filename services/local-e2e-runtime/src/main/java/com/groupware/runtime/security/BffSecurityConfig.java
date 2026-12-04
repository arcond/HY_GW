package com.groupware.runtime.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

/**
 * [2계층 BFF 보안 체인 — Keycloak OIDC 로그인 + HttpOnly 세션 쿠키]
 * - 브라우저는 토큰이나 신원 헤더를 보내지 않는다. 로그인은 /oauth2/authorization/keycloak 에서 시작한다.
 * - /bff/** API는 미인증 시 로그인 페이지로 302 하지 않고 401을 반환한다 (SPA가 로그인으로 이동).
 * - 세션 쿠키 기반이므로 CSRF 토큰(XSRF-TOKEN 쿠키 → X-XSRF-TOKEN 헤더)을 강제한다.
 * - SSO(groupware.security.idp-hint): Keycloak 로그인 화면을 건너뛰고 포털 IdP로 바로 보낸다. ?direct=1 이면 Keycloak 화면.
 */
@Configuration
public class BffSecurityConfig {

    @Value("${groupware.security.frontend-url:http://localhost:5173/}")
    private String frontendUrl;

    @Value("${groupware.security.idp-hint:}")
    private String idpHint;

    @Value("${groupware.security.logout-url:}")
    private String logoutUrl;

    @Bean
    public SecurityFilterChain bffSecurityChain(HttpSecurity http, ClientRegistrationRepository clients) throws Exception {
        // 기밀 클라이언트라도 PKCE(S256)를 함께 사용해 인가 코드 탈취·주입을 차단 (Keycloak 측에서도 필수)
        DefaultOAuth2AuthorizationRequestResolver pkceResolver =
            new DefaultOAuth2AuthorizationRequestResolver(clients, "/oauth2/authorization");
        pkceResolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        OAuth2AuthorizationRequestResolver loginResolver =
            idpHint.isBlank() ? pkceResolver : withIdpHint(clients, pkceResolver, idpHint);

        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null); // 매 요청마다 토큰을 로드해 XSRF-TOKEN 쿠키를 내려준다

        http
            .authorizeHttpRequests(a -> a
                .requestMatchers("/bff/v1/health", "/error").permitAll()
                .anyRequest().authenticated())
            .oauth2Login(o -> o
                .authorizationEndpoint(a -> a.authorizationRequestResolver(loginResolver))
                .defaultSuccessUrl(frontendUrl, true))
            .logout(l -> l.logoutUrl("/bff/v1/logout").logoutSuccessUrl(logoutUrl.isBlank() ? frontendUrl : logoutUrl))
            .csrf(c -> c
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(csrfHandler))
            .cors(Customizer.withDefaults())
            .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                new AntPathRequestMatcher("/bff/**")));
        return http.build();
    }

    /** kc_idp_hint 를 붙인 인가 요청 (?direct=1 이면 붙이지 않은 기존 요청). */
    static OAuth2AuthorizationRequestResolver withIdpHint(
        ClientRegistrationRepository clients, OAuth2AuthorizationRequestResolver direct, String hint
    ) {
        DefaultOAuth2AuthorizationRequestResolver hinted =
            new DefaultOAuth2AuthorizationRequestResolver(clients, "/oauth2/authorization");
        hinted.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce()
            .andThen(b -> b.additionalParameters(p -> p.put("kc_idp_hint", hint))));
        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return pick(request).resolve(request);
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
                return pick(request).resolve(request, registrationId);
            }

            private OAuth2AuthorizationRequestResolver pick(HttpServletRequest request) {
                return "1".equals(request.getParameter("direct")) ? direct : hinted;
            }
        };
    }
}
