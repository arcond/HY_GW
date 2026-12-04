package com.groupware.runtime.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import static org.assertj.core.api.Assertions.assertThat;

/** SSO 로그인: 기본은 포털 IdP(kc_idp_hint)로, ?direct=1 은 Keycloak 로그인 화면으로. 둘 다 PKCE 유지. */
public class IdpHintResolverTest {

    private final InMemoryClientRegistrationRepository clients = new InMemoryClientRegistrationRepository(
        ClientRegistration.withRegistrationId("keycloak")
            .clientId("portal-bff").clientSecret("x")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .scope("openid")
            .authorizationUri("https://kc.example/auth").tokenUri("https://kc.example/token")
            .build());

    private String loginUri(boolean direct) {
        DefaultOAuth2AuthorizationRequestResolver plain =
            new DefaultOAuth2AuthorizationRequestResolver(clients, "/oauth2/authorization");
        plain.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        OAuth2AuthorizationRequestResolver resolver = BffSecurityConfig.withIdpHint(clients, plain, "portal");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/keycloak");
        req.setServletPath("/oauth2/authorization/keycloak");
        if (direct) {
            req.setQueryString("direct=1");
            req.addParameter("direct", "1");
        }
        return resolver.resolve(req).getAuthorizationRequestUri();
    }

    @Test
    void addsIdpHintUnlessDirect() {
        assertThat(loginUri(false)).contains("kc_idp_hint=portal").contains("code_challenge_method=S256");
        assertThat(loginUri(true)).doesNotContain("kc_idp_hint").contains("code_challenge_method=S256");
    }
}
