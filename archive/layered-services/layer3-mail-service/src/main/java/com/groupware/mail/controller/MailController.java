package com.groupware.mail.controller;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.mail.adapter.MailProviderAdapter;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/v1/mail")
public class MailController {
    private final MailProviderAdapter adapter;
    public MailController(MailProviderAdapter adapter) { this.adapter = adapter; }

    @GetMapping("/inbox")
    @RequireGroupwareAuthz(resource = "MAIL", action = "READ")
    public List<MailProviderAdapter.MailMessageSummary> inbox(AuthContext ctx, @RequestParam(defaultValue = "20") int limit) {
        return adapter.listInbox(ctx.userId() + "@company.local", limit);
    }

    @PostMapping("/send")
    @RequireGroupwareAuthz(resource = "MAIL", action = "CREATE")
    public void send(AuthContext ctx, @RequestBody MailProviderAdapter.SendMailCommand cmd) {
        // 발신자는 클라이언트 값이 아니라 인증된 사용자 계정으로 고정 (타인 명의 발송 차단)
        adapter.sendMail(new MailProviderAdapter.SendMailCommand(
            ctx.userId() + "@company.local", cmd.toAddresses(), cmd.subject(), cmd.htmlBody()
        ));
    }
}
