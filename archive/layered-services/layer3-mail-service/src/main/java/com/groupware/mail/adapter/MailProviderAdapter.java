package com.groupware.mail.adapter;

import java.time.Instant;
import java.util.List;

/** [공통 이메일 어댑터 인터페이스 — 상용 표준: Microsoft 365 Graph API 규격] */
public interface MailProviderAdapter {
    record MailMessageSummary(String messageId, String subject, String fromAddress, List<String> toAddresses, String preview, Instant receivedAtUtc) {}
    record SendMailCommand(String senderEmail, List<String> toAddresses, String subject, String htmlBody) {}

    List<MailMessageSummary> listInbox(String userEmail, int limit);
    void sendMail(SendMailCommand command);
    void suspendMailbox(String userEmail, String reason);
}
