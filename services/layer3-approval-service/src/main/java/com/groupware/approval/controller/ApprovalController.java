package com.groupware.approval.controller;

import com.groupware.approval.entity.ApprovalDocumentEntity;
import com.groupware.approval.entity.ApprovalFormTemplateEntity;
import com.groupware.approval.service.ApprovalWorkflowService;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/** [사용자용 전자결재 컨트롤러] — AuthContextArgumentResolver가 검증된 컨텍스트를 자동 주입합니다. */
@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {
    private final ApprovalWorkflowService service;
    public ApprovalController(ApprovalWorkflowService service) { this.service = service; }

    public record DecisionRequest(String decisionType, String comment) {}

    @GetMapping("/forms")
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<ApprovalFormTemplateEntity> listForms(AuthContext ctx) {
        return service.listAvailableForms(ctx);
    }

    @PostMapping("/documents/{docId}/decision")
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "APPROVE")
    public ApprovalDocumentEntity decide(AuthContext ctx, @PathVariable Long docId, @RequestBody DecisionRequest req) {
        return service.processDecision(ctx, docId, req.decisionType(), req.comment());
    }
}
