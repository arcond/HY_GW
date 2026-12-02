package com.groupware.mail.adapter;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.List;

/** [로컬 개발용 Mailpit SMTP 어댑터] */
@Component
@ConditionalOnProperty(name = "groupware.mail.provider", havingValue = "mailpit", matchIfMissing = true)
public class MailpitLocalAdapter implements MailProviderAdapter {
    private final JavaMailSender mailSender;
    public MailpitLocalAdapter(JavaMailSender mailSender) { this.mailSender = mailSender; }

    @Override
    public List<MailMessageSummary> listInbox(String userEmail, int limit) {
        return List.of(new MailMessageSummary(
            "mailpit-001", "[로컬 Mailpit] 이메일 어댑터 정상 연동", "noreply@company.local",
            List.of(userEmail), "운영 시 groupware.mail.provider=m365로 Microsoft 365 Graph API 전환", Instant.now()
        ));
    }

    @Override
    public void sendMail(SendMailCommand cmd) {
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(cmd.senderEmail());
        msg.setTo(cmd.toAddresses().toArray(String[]::new));
        msg.setSubject(cmd.subject());
        msg.setText(cmd.htmlBody());
        mailSender.send(msg);
    }

    @Override
    public void suspendMailbox(String userEmail, String reason) {
        // 개발 환경 로그 기록
    }
}
