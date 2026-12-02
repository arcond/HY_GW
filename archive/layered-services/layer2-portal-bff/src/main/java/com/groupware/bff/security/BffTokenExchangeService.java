package com.groupware.bff.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * [2계층 BFF 토큰 교환 서비스 — Keycloak RFC 8693 Token Exchange 실제 호출 구조]
 * - 브라우저에는 HttpOnly 세션 쿠키만 발급하고, 내부 3계층 서비스 호출 시에만
 *   대상 서비스(audience)로 범위가 축소된 내부 Access Token으로 교환합니다.
 */
@Service
public class BffTokenExchangeService {

    private final RestClient restClient = RestClient.create();

    @Value("${groupware.keycloak.token-uri}")
    private String tokenUri;

    @Value("${groupware.keycloak.client-id}")
    private String clientId;

    @Value("${groupware.keycloak.client-secret}")
    private String clientSecret;

    @SuppressWarnings("unchecked")
    public String exchangeForAudience(String subjectToken, String targetAudience) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("subject_token", subjectToken);
        form.add("subject_token_type", "urn:ietf:params:oauth:token-type:access_token");
        form.add("audience", targetAudience);

        Map<String, Object> response = restClient.post()
            .uri(tokenUri)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body(Map.class);

        return response != null ? String.valueOf(response.get("access_token")) : subjectToken;
    }
}
