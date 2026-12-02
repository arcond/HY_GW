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
        adapter.sendMail(cmd);
    }
}
