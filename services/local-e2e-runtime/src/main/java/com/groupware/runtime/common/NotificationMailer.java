package com.groupware.runtime.common;

import com.groupware.authz.model.AuthContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * [업무 알림 메일 발송]
 * 알림 실패가 결재·게시 트랜잭션을 실패시키지 않도록 예외를 삼키고 경고 로그만 남긴다.
 * - 보안 의도: 호출 측은 대외비 본문을 메일에 싣지 않는다 (메일은 사내망·정규직 조건 밖으로 전달될 수 있음).
 */
@Component
public class NotificationMailer {

    private static final Logger log = LoggerFactory.getLogger(NotificationMailer.class);
    private static final String MAIL_DOMAIN = "@company.local";

    private final JavaMailSender mailSender;

    public NotificationMailer(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    /** 사용자 ID → 사내 메일 주소 (로컬 Mailpit 규칙) */
    public static String addressOf(String userId) {
        return userId + MAIL_DOMAIN;
    }

    public static String addressOf(AuthContext ctx) {
        return addressOf(ctx.userId());
    }

    public void sendSilently(String to, String subject, String body) {
        try {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setFrom("approval-bot" + MAIL_DOMAIN);
            msg.setTo(to);
            msg.setSubject(subject);
            msg.setText(body);
            mailSender.send(msg);
        } catch (Exception e) {
            log.warn("알림 메일 발송 실패: to={}, reason={}", to, e.getMessage());
        }
    }
}
