package com.groupware.approval.controller;

import com.groupware.approval.entity.ApprovalFormTemplateEntity;
import com.groupware.approval.service.ApprovalWorkflowService;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import org.springframework.web.bind.annotation.*;

/** [관리자 전용] 전자결재 양식·워크플로우 규칙 동적 추가 컨트롤러 */
@RestController
@RequestMapping("/api/v1/admin/approval-forms")
public class AdminApprovalFormController {
    private final ApprovalWorkflowService service;
    public AdminApprovalFormController(ApprovalWorkflowService service) { this.service = service; }

    @PostMapping
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public ApprovalFormTemplateEntity createForm(AuthContext ctx, @RequestBody ApprovalFormTemplateEntity req) {
        return service.createFormTemplate(ctx, req);
    }
}
