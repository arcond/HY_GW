package com.groupware.mail.adapter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * [상용 표준 어댑터: Microsoft 365 Graph API + SAML 2.0 SSO]
 * 중국 법인 포함 전 법인에서 차단 없이 단일 표준으로 사용하며, 퇴사자 계정 정지 훅을 제공합니다.
 */
@Component
@ConditionalOnProperty(name = "groupware.mail.provider", havingValue = "m365")
public class Microsoft365GraphAdapter implements MailProviderAdapter {

    private final RestClient restClient = RestClient.create();

    @Value("${groupware.mail.m365.graph-base-url}")
    private String graphBaseUrl;

    private String acquireGraphAccessToken() {
        // 운영 구현: Azure Entra ID Client Credentials / OBO 토큰 캐시에서 Bearer 토큰 획득
        return System.getenv().getOrDefault("M365_GRAPH_BEARER_TOKEN", "");
    }

    @Override
    public List<MailMessageSummary> listInbox(String userEmail, int limit) {
        // GET {graphBaseUrl}/users/{userEmail}/mailFolders/inbox/messages?$top={limit}
        return List.of();
    }

    @Override
    public void sendMail(SendMailCommand cmd) {
        Map<String, Object> body = Map.of(
            "message", Map.of(
                "subject", cmd.subject(),
                "body", Map.of("contentType", "HTML", "content", cmd.htmlBody()),
                "toRecipients", cmd.toAddresses().stream().map(a -> Map.of("emailAddress", Map.of("address", a))).toList()
            ),
            "saveToSentItems", true
        );
        restClient.post()
            .uri(graphBaseUrl + "/users/{email}/sendMail", cmd.senderEmail())
            .header("Authorization", "Bearer " + acquireGraphAccessToken())
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toBodilessEntity();
    }

    @Override
    public void suspendMailbox(String userEmail, String reason) {
        // 퇴사자 메일 유출 원천 차단: 계정 비활성화 + 모든 활성 세션 강제 만료
        restClient.patch()
            .uri(graphBaseUrl + "/users/{email}", userEmail)
            .header("Authorization", "Bearer " + acquireGraphAccessToken())
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("accountEnabled", false))
            .retrieve()
            .toBodilessEntity();

        restClient.post()
            .uri(graphBaseUrl + "/users/{email}/revokeSignInSessions", userEmail)
            .header("Authorization", "Bearer " + acquireGraphAccessToken())
            .retrieve()
            .toBodilessEntity();
    }
}
