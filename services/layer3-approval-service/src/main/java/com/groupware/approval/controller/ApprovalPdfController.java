package com.groupware.approval.controller;

import com.groupware.approval.entity.ApprovalDocumentEntity;
import com.groupware.approval.repository.ApprovalDocumentRepository;
import com.groupware.approval.service.ApprovalPdfExportService;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import jakarta.persistence.EntityManager;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * [결재문서 PDF 출력 컨트롤러 — ABAC DOWNLOAD 통제 + 대외비 캐시 차단]
 * - 사외망 환경에서는 INTERNAL/CONFIDENTIAL 결재 문서 PDF 다운로드를 PolicyEvaluator가 즉시 차단합니다.
 * - 중국/베트남 로컬 Edge 프록시에 캐시되지 않도록 Cache-Control: no-store를 강제합니다.
 */
@RestController
@RequestMapping("/api/v1/approvals/documents")
public class ApprovalPdfController {

    private final EntityManager em;
    private final TenantRlsHelper rlsHelper;
    private final ApprovalDocumentRepository docRepo;
    private final PolicyEvaluator policyEvaluator;
    private final ApprovalPdfExportService pdfService;

    public ApprovalPdfController(
        EntityManager em, TenantRlsHelper rlsHelper,
        ApprovalDocumentRepository docRepo, PolicyEvaluator policyEvaluator,
        ApprovalPdfExportService pdfService
    ) {
        this.em = em; this.rlsHelper = rlsHelper;
        this.docRepo = docRepo; this.policyEvaluator = policyEvaluator;
        this.pdfService = pdfService;
    }

    @GetMapping("/{docId}/pdf")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "DOWNLOAD")
    public ResponseEntity<byte[]> exportPdf(AuthContext ctx, @PathVariable Long docId) {
        rlsHelper.applyTenantScope(em, ctx);
        ApprovalDocumentEntity doc = docRepo.findById(docId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다."));

        // 문서의 실제 보안등급 및 결재선 인가자 목록으로 ABAC 재검증
        Set<String> authorizedUsers = new HashSet<>();
        authorizedUsers.add(doc.getDrafterUserId());
        doc.getSteps().forEach(s -> {
            authorizedUsers.add(s.getApproverUserId());
            if (s.getActedByUserId() != null) authorizedUsers.add(s.getActedByUserId());
        });

        AuthzDecision decision = policyEvaluator.evaluate(ctx, "APPROVAL_DOC", "DOWNLOAD", Map.of(
            "company_code", doc.getCompanyCode(),
            "security_level", String.valueOf(doc.getSecurityLevel()),
            "authorized_user_ids", authorizedUsers,
            "resource_id", String.valueOf(doc.getDocId())
        ));
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }

        byte[] pdfBytes = pdfService.renderDocumentPdf(doc, ctx);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.attachment()
            .filename(doc.getDocNo() + ".pdf", StandardCharsets.UTF_8).build());
        headers.setCacheControl(CacheControl.noStore().mustRevalidate());

        return new ResponseEntity<>(pdfBytes, headers, HttpStatus.OK);
    }
}
