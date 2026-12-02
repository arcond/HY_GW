package com.groupware.runtime.mail;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.NotificationMailer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * [메일] Mailpit SMTP 발송 + Mailpit REST API 받은편지함 조회
 */
@RestController
@RequestMapping("/bff/v1/mail")
public class MailController {

    private final DbAuditAndRlsSupport rlsAudit;
    private final JavaMailSender mailSender;
    private final RestClient restClient = RestClient.create();

    @Value("${groupware.mailpit.api-url:http://mailpit:8025/api/v1}")
    private String mailpitApiUrl;

    public MailController(DbAuditAndRlsSupport rlsAudit, JavaMailSender mailSender) {
        this.rlsAudit = rlsAudit;
        this.mailSender = mailSender;
    }

    @GetMapping("/inbox")
    @RequireGroupwareAuthz(resource = "MAIL", action = "READ")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listInbox(AuthContext ctx) {
        // 로그인 사용자 주소로 수신된 메일만 조회한다 (Mailpit 검색 API의 to: 필터 + 서버 측 재확인).
        String myAddress = NotificationMailer.addressOf(ctx);
        try {
            URI uri = UriComponentsBuilder.fromUriString(mailpitApiUrl + "/search")
                .queryParam("query", "to:\"" + myAddress + "\"")
                .queryParam("limit", 50)
                .encode()
                .build()
                .toUri();
            Map<String, Object> res = restClient.get().uri(uri).retrieve().body(Map.class);
            if (res != null && res.get("messages") instanceof List<?> list) {
                return ((List<Map<String, Object>>) list).stream()
                    .filter(m -> isAddressedTo(m, myAddress))
                    .toList();
            }
        } catch (Exception ignored) {}
        return List.of();
    }

    /** Mailpit 메시지의 To/Cc 목록에 주소가 실제로 포함되는지 확인 (검색 결과를 그대로 믿지 않음) */
    private static boolean isAddressedTo(Map<String, Object> message, String address) {
        for (String field : List.of("To", "Cc")) {
            if (message.get(field) instanceof List<?> recipients) {
                for (Object r : recipients) {
                    if (r instanceof Map<?, ?> rm && address.equalsIgnoreCase(String.valueOf(rm.get("Address")))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @PostMapping("/send")
    @Transactional
    @RequireGroupwareAuthz(resource = "MAIL", action = "CREATE")
    public Map<String, Object> sendMail(AuthContext ctx, @RequestBody Map<String, String> req) {
        rlsAudit.applyRls(ctx);
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(NotificationMailer.addressOf(ctx)); // 발신자는 로그인 사용자로 고정
        msg.setTo(req.get("to"));
        msg.setSubject(req.get("subject"));
        msg.setText(req.getOrDefault("body", ""));
        mailSender.send(msg);
        rlsAudit.recordAudit(ctx, "mail-service", "MAIL", req.get("to"), "CREATE", "ALLOW");
        return Map.of("sent", true, "provider", "mailpit-smtp");
    }
}
