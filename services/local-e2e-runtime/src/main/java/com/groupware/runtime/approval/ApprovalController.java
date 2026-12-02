package com.groupware.runtime.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.NotificationMailer;
import com.groupware.runtime.common.ResourceAuthorizer;
import com.groupware.runtime.common.SecurityLevels;
import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/**
 * [전자결재] 양식 조회·관리자 추가, 문서 목록·기안·승인/반려/대결/전결, PDF 출력
 * - 보안 의도: 결재선은 서버가 계산하고(ApprovalLineResolver), 처리·다운로드 권한은
 *   DB에서 조회한 결재자·보안등급으로 다시 판정한다.
 */
@RestController
@RequestMapping("/bff/v1")
public class ApprovalController {

    private static final Set<String> DECISION_TYPES = Set.of("APPROVE", "REJECT", "DELEGATE", "ARBITRARY");

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final NotificationMailer mailer;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver approvalLineResolver;

    public ApprovalController(
        JdbcTemplate jdbc,
        DbAuditAndRlsSupport rlsAudit,
        ResourceAuthorizer authorizer,
        NotificationMailer mailer,
        ObjectMapper objectMapper,
        ApprovalLineResolver approvalLineResolver
    ) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.mailer = mailer;
        this.objectMapper = objectMapper;
        this.approvalLineResolver = approvalLineResolver;
    }

    // ── 결재 양식 ─────────────────────────────────────────────

    @GetMapping("/approvals/forms")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> listApprovalForms(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        return jdbc.queryForList(
            "SELECT form_id, company_code, form_code, form_name, workflow_type, min_security_level, created_at_utc " +
            "FROM approval_form_templates WHERE active_yn = TRUE AND company_code IN ('ALL', ?) ORDER BY form_id ASC",
            ctx.activeCompanyCode()
        );
    }

    @PostMapping("/admin/approval-forms")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> createApprovalForm(AuthContext ctx, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String company = String.valueOf(req.getOrDefault("companyCode", ctx.activeCompanyCode())).trim().toUpperCase(Locale.ROOT);
        // 관리자는 현재 활성 법인 양식만 추가 가능. 전사 공통(ALL)은 SYSTEM_ADMIN만.
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", company));
        String formCode = String.valueOf(req.get("formCode")).toUpperCase();
        String formName = String.valueOf(req.get("formName"));
        String wfType = String.valueOf(req.getOrDefault("workflowType", "STANDARD"));
        String minSec = String.valueOf(req.getOrDefault("minSecurityLevel", "INTERNAL"));

        String schemaJson = objectMapper.writeValueAsString(Map.of("fields", List.of("title", "content")));
        String stepsJson = objectMapper.writeValueAsString(List.of(Map.of("role", "DEPT_HEAD", "timeoutHours", 24)));

        Long formId = jdbc.queryForObject(
            "INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by) " +
            "VALUES (1, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?) RETURNING form_id",
            Long.class, company, formCode, formName, wfType, schemaJson, stepsJson, minSec, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", String.valueOf(formId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("formId", formId, "companyCode", company, "formCode", formCode, "formName", formName, "workflowType", wfType, "minSecurityLevel", minSec);
    }

    // ── 결재 문서 ─────────────────────────────────────────────

    @GetMapping("/approvals/documents")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> listApprovalDocs(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT d.doc_id, d.doc_no, d.company_code, d.dept_id, d.form_id, f.form_name, d.drafter_user_id, d.title, " +
            "d.payload_json::text AS payload_json, d.security_level, d.status, d.current_step_order, d.created_at_utc " +
            "FROM approval_documents d JOIN approval_form_templates f ON d.form_id = f.form_id " +
            "WHERE d.company_code = ? ORDER BY d.doc_id DESC",
            ctx.activeCompanyCode()
        );
        for (Map<String, Object> doc : docs) {
            Long docId = ((Number) doc.get("doc_id")).longValue();
            List<Map<String, Object>> steps = jdbc.queryForList(
                "SELECT step_order, approver_user_id, acted_by_user_id, step_type, decision_status, comment, decided_at_utc " +
                "FROM approval_line_steps WHERE doc_id = ? ORDER BY step_order ASC",
                docId
            );
            doc.put("steps", steps);
        }
        return docs;
    }

    @PostMapping("/approvals/documents")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> draftDocument(AuthContext ctx, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        if (!(req.get("formId") instanceof Number formNo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "formId가 필요합니다.");
        }
        Long formId = formNo.longValue();
        List<Map<String, Object>> forms = jdbc.queryForList(
            "SELECT default_steps_json::text AS default_steps_json, min_security_level FROM approval_form_templates " +
            "WHERE form_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            formId, ctx.activeCompanyCode()
        );
        if (forms.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재 법인에서 사용할 수 없는 결재 양식입니다.");
        }
        Map<String, Object> form = forms.get(0);
        String title = String.valueOf(req.get("title"));
        String content = String.valueOf(req.getOrDefault("content", ""));
        String secLevel = SecurityLevels.requireValid(req.getOrDefault("securityLevel", "INTERNAL"));
        // 양식의 최소 보안등급보다 낮게 기안할 수 없다 (예: 설비투자 품의서를 PUBLIC으로 낮춰 노출하는 것 차단)
        String minSecLevel = String.valueOf(form.get("min_security_level"));
        if (SecurityLevels.rank(secLevel, 0) < SecurityLevels.rank(minSecLevel, 2)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 양식은 보안등급 " + minSecLevel + " 이상으로만 기안할 수 있습니다.");
        }
        // 결재선은 서버가 양식 정의 + ERP 조직 계층으로 계산한다 (클라이언트 지정 불가, 기안자 자기 결재 불가)
        List<ApprovalLineResolver.ResolvedStep> line = approvalLineResolver.resolve(
            ctx.activeCompanyCode(), ctx.userId(), ctx.activeDeptId(), (String) form.get("default_steps_json")
        );
        String docNo = ctx.activeCompanyCode() + "-2026-" + String.format("%05d", (int) (System.currentTimeMillis() % 100000));
        String payloadJson = objectMapper.writeValueAsString(Map.of("content", content));

        Long docId = jdbc.queryForObject(
            "INSERT INTO approval_documents (doc_no, company_code, dept_id, form_id, drafter_user_id, title, payload_json, security_level, status, current_step_order) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'IN_PROGRESS', 1) RETURNING doc_id",
            Long.class, docNo, ctx.activeCompanyCode(), ctx.activeDeptId(), formId, ctx.userId(), title, payloadJson, secLevel
        );

        for (ApprovalLineResolver.ResolvedStep step : line) {
            jdbc.update(
                "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, sla_timeout_hours, decision_status) " +
                "VALUES (?, ?, ?, ?, 'APPROVAL', ?, 'PENDING')",
                docId, ctx.activeCompanyCode(), step.stepOrder(), step.approverUserId(), step.timeoutHours()
            );
        }
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) VALUES (?, ?, ?, 'SUBMIT', 0, 'DRAFT', 'IN_PROGRESS', '신규 기안 상신')",
            docId, ctx.activeCompanyCode(), ctx.userId()
        );

        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "CREATE", "ALLOW");
        // 대외비 문서는 메일 제목·본문에 내용을 싣지 않는다 (메일은 사내망/정규직 조건 밖으로 전달될 수 있음)
        String mailBody = "신규 결재 문서가 상신되었습니다.\n보안등급: " + secLevel
            + ("CONFIDENTIAL".equals(secLevel) ? "\n내용: [대외비] 그룹웨어에서 확인하세요." : "\n내용: " + content);
        // 결재 요청 알림은 계산된 1단계 결재자에게만 발송
        mailer.sendSilently(NotificationMailer.addressOf(line.get(0).approverUserId()),
            "[결재 요청] " + docNo + " " + mailTitle(title, secLevel), mailBody);
        return Map.of("docId", docId, "docNo", docNo, "status", "IN_PROGRESS");
    }

    @PostMapping("/approvals/documents/{docId}/decision")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "APPROVE")
    public Map<String, Object> decideDocument(AuthContext ctx, @PathVariable Long docId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        String action = String.valueOf(req.getOrDefault("decisionType", "")).trim().toUpperCase(Locale.ROOT);
        if (!DECISION_TYPES.contains(action)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 결재 처리 유형입니다: " + action);
        }
        Object rawComment = req.get("comment");
        String comment = rawComment == null ? "" : String.valueOf(rawComment);

        // 1) 활성 법인 문서만, 동시 처리 방지를 위해 행 잠금
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT d.doc_no, d.title, d.drafter_user_id, d.company_code, d.status, d.current_step_order, d.security_level, f.workflow_type " +
            "FROM approval_documents d JOIN approval_form_templates f ON f.form_id = d.form_id " +
            "WHERE d.doc_id = ? AND d.company_code = ? FOR UPDATE OF d",
            docId, ctx.activeCompanyCode()
        );
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        Map<String, Object> doc = docs.get(0);
        String docCompany = String.valueOf(doc.get("company_code"));
        String prevStatus = String.valueOf(doc.get("status"));
        String securityLevel = String.valueOf(doc.get("security_level"));
        int currentOrder = ((Number) doc.get("current_step_order")).intValue();

        // 2) 진행 중 문서만 처리 (완료/반려 문서 재처리 차단)
        if (!"IN_PROGRESS".equals(prevStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리가 완료된 결재 문서입니다.");
        }

        List<Map<String, Object>> steps = jdbc.queryForList(
            "SELECT approver_user_id, decision_status FROM approval_line_steps WHERE doc_id = ? AND step_order = ? FOR UPDATE",
            docId, currentOrder
        );
        if (steps.isEmpty() || !"PENDING".equals(String.valueOf(steps.get(0).get("decision_status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "현재 결재 단계가 유효하지 않습니다.");
        }
        String approver = String.valueOf(steps.get(0).get("approver_user_id"));

        // 3) 현재 단계 지정 결재자 본인 또는 유효 기간·보안등급 범위 안의 대결자만 처리 가능
        boolean isDesignated = approver.equals(ctx.userId());
        boolean isAgent = !isDesignated && hasValidAgency(docCompany, approver, ctx.userId(), securityLevel);
        List<String> actors = isAgent ? List.of(approver, ctx.userId()) : List.of(approver);
        authorizer.require(ctx, "APPROVAL_DOC", "APPROVE", Map.of(
            "company_code", docCompany,
            "security_level", securityLevel,
            "approver_ids", actors,
            "authorized_user_ids", actors,
            "resource_id", String.valueOf(docId)
        ));

        if ("DELEGATE".equals(action) && !isAgent) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대결 처리는 위임받은 대결자만 할 수 있습니다.");
        }
        // 전결: 지정 결재자 본인만, CRITICAL 워크플로우 양식은 전결 불가 (잠정 규칙 — 양식별 전결 규정 도입 시 교체)
        if ("ARBITRARY".equals(action) && (!isDesignated || "CRITICAL".equals(String.valueOf(doc.get("workflow_type"))))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 문서는 전결 처리할 수 없습니다.");
        }

        String stepStatus = switch (action) {
            case "REJECT" -> "REJECTED";
            case "ARBITRARY" -> "ARBITRARY_APPROVED";
            default -> isAgent ? "DELEGATED" : "APPROVED";
        };
        jdbc.update(
            "UPDATE approval_line_steps SET decision_status = ?, acted_by_user_id = ?, comment = ?, decided_at_utc = (NOW() AT TIME ZONE 'UTC') " +
            "WHERE doc_id = ? AND step_order = ? AND decision_status = 'PENDING'",
            stepStatus, isAgent ? ctx.userId() : null, comment, docId, currentOrder
        );

        Integer lastOrder = jdbc.queryForObject("SELECT MAX(step_order) FROM approval_line_steps WHERE doc_id = ?", Integer.class, docId);
        int maxOrder = lastOrder != null ? lastOrder : currentOrder;
        String nextStatus = prevStatus;
        int nextOrder = currentOrder;
        if ("REJECT".equals(action)) {
            nextStatus = "REJECTED";
        } else if ("ARBITRARY".equals(action) || currentOrder >= maxOrder) {
            nextStatus = "APPROVED";
        } else {
            nextOrder = currentOrder + 1;
        }

        jdbc.update(
            "UPDATE approval_documents SET status = ?, current_step_order = ?, completed_at_utc = CASE WHEN ? IN ('APPROVED','REJECTED') THEN (NOW() AT TIME ZONE 'UTC') ELSE NULL END " +
            "WHERE doc_id = ? AND status = 'IN_PROGRESS'",
            nextStatus, nextOrder, nextStatus, docId
        );
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            docId, docCompany, ctx.userId(), action, currentOrder, prevStatus, nextStatus, comment
        );

        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), action, "ALLOW");
        notifyDecision(doc, docId, nextStatus, nextOrder, stepStatus, comment, ctx.userId());
        return Map.of("docId", docId, "status", nextStatus, "stepStatus", stepStatus);
    }

    /**
     * 결재 처리 알림. 수신자는 DB의 결재선·기안자로만 정한다 (요청 값·고정 주소 사용 금지).
     * - 최종 승인/반려: 기안자에게 결과 알림
     * - 다음 단계로 진행: 다음 단계 결재자에게 결재 요청 알림
     * - 대외비 문서는 제목·의견을 메일에 싣지 않는다.
     * - 처리자 본인에게는 보내지 않는다.
     */
    private void notifyDecision(Map<String, Object> doc, Long docId, String nextStatus, int nextOrder,
                                String stepStatus, String comment, String actorUserId) {
        String docNo = String.valueOf(doc.get("doc_no"));
        String securityLevel = String.valueOf(doc.get("security_level"));
        String title = mailTitle(String.valueOf(doc.get("title")), securityLevel);
        String commentLine = "CONFIDENTIAL".equals(securityLevel)
            ? "\n의견: [대외비] 그룹웨어에서 확인하세요." : "\n의견: " + comment;

        if ("APPROVED".equals(nextStatus) || "REJECTED".equals(nextStatus)) {
            String drafter = String.valueOf(doc.get("drafter_user_id"));
            String result = "APPROVED".equals(nextStatus) ? "완료" : "반려";
            if (!drafter.equals(actorUserId)) {
                mailer.sendSilently(NotificationMailer.addressOf(drafter), "[결재 " + result + "] " + docNo + " " + title,
                    "기안하신 문서의 결재가 " + result + "되었습니다.\n처리: " + stepStatus + " (" + actorUserId + ")" + commentLine);
            }
            return;
        }
        List<String> next = jdbc.queryForList(
            "SELECT approver_user_id FROM approval_line_steps WHERE doc_id = ? AND step_order = ? AND decision_status = 'PENDING'",
            String.class, docId, nextOrder
        );
        if (!next.isEmpty() && !next.get(0).equals(actorUserId)) {
            mailer.sendSilently(NotificationMailer.addressOf(next.get(0)), "[결재 요청] " + docNo + " " + title,
                "결재 차례가 되었습니다.\n이전 단계: " + stepStatus + " (" + actorUserId + ")\n보안등급: " + securityLevel + commentLine);
        }
    }

    /** 대외비 문서는 메일 제목에 문서 제목을 노출하지 않는다 */
    private static String mailTitle(String title, String securityLevel) {
        return "CONFIDENTIAL".equals(securityLevel) ? "[대외비 문서]" : title;
    }

    /** 대결 위임: 같은 법인, 활성, 유효기간 내, 위임 범위(agency_scope)가 문서 보안등급 이상인 경우만 인정 */
    private boolean hasValidAgency(String company, String granter, String agent, String docSecurityLevel) {
        List<String> scopes = jdbc.queryForList(
            "SELECT agency_scope FROM approval_agencies WHERE company_code = ? AND granter_user_id = ? AND agency_user_id = ? " +
            "AND active_yn = TRUE AND valid_from_utc <= NOW() AND valid_to_utc > NOW()",
            String.class, company, granter, agent
        );
        int required = SecurityLevels.rank(docSecurityLevel, 2);
        return scopes.stream().anyMatch(scope -> SecurityLevels.rank(scope, 0) >= required);
    }

    // ── PDF 출력 ─────────────────────────────────────────────

    @GetMapping("/approvals/documents/{docId}/pdf")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "DOWNLOAD")
    public ResponseEntity<byte[]> exportApprovalPdf(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT doc_id, doc_no, company_code, title, security_level, status, drafter_user_id, payload_json::text AS payload_json, created_at_utc " +
            "FROM approval_documents WHERE doc_id = ? AND company_code = ?",
            docId, ctx.activeCompanyCode()
        );
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        Map<String, Object> doc = docs.get(0);

        // 열람 인가자 = 기안자 + 결재선 지정 결재자 + 실제 처리한 대결자 (요청자 본인을 임의로 넣지 않는다)
        Set<String> authorizedUsers = new HashSet<>();
        authorizedUsers.add(String.valueOf(doc.get("drafter_user_id")));
        jdbc.queryForList("SELECT approver_user_id, acted_by_user_id FROM approval_line_steps WHERE doc_id = ?", docId)
            .forEach(step -> {
                if (step.get("approver_user_id") != null) authorizedUsers.add(String.valueOf(step.get("approver_user_id")));
                if (step.get("acted_by_user_id") != null) authorizedUsers.add(String.valueOf(step.get("acted_by_user_id")));
            });

        AuthzDecision decision = authorizer.evaluate(ctx, "APPROVAL_DOC", "DOWNLOAD", Map.of(
            "company_code", doc.get("company_code"),
            "security_level", String.valueOf(doc.get("security_level")),
            "authorized_user_ids", authorizedUsers,
            "resource_id", String.valueOf(docId)
        ));
        if (!decision.allowed()) {
            // 거부 기록은 예외 롤백과 무관하게 남도록 별도 트랜잭션으로 저장
            rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "DOWNLOAD", "DENY");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }

        // 다운로드 허용 기록 (읽기 전용 트랜잭션이므로 별도 쓰기 트랜잭션으로 저장)
        rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "DOWNLOAD", "ALLOW");

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document pdf = new Document();
            PdfWriter.getInstance(pdf, baos);
            pdf.open();
            pdf.add(new Paragraph("[SECURITY: " + doc.get("security_level") + " | USER: " + ctx.userId() + " | UTC: " + Instant.now() + "]"));
            pdf.add(new Paragraph("Document No: " + doc.get("doc_no")));
            pdf.add(new Paragraph("Title: " + doc.get("title")));
            pdf.add(new Paragraph("Status: " + doc.get("status")));
            pdf.add(new Paragraph("Payload: " + doc.get("payload_json")));
            pdf.close();

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.attachment().filename(doc.get("doc_no") + ".pdf", StandardCharsets.UTF_8).build());
            headers.setCacheControl(CacheControl.noStore().mustRevalidate());
            return new ResponseEntity<>(baos.toByteArray(), headers, HttpStatus.OK);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF 생성 오류");
        }
    }
}
