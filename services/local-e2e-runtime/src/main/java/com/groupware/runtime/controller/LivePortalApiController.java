package com.groupware.runtime.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.runtime.service.ApprovalLineResolver;
import com.groupware.runtime.service.DbAuditAndRlsSupport;
import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * [Live E2E BFF -> PostgreSQL(RLS) + Mailpit 통합 컨트롤러]
 */
@RestController
@RequestMapping("/bff/v1")
public class LivePortalApiController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final PolicyEvaluator policyEvaluator;
    private final JavaMailSender mailSender;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver approvalLineResolver;
    private final RestClient restClient = RestClient.create();

    @Value("${groupware.mailpit.api-url:http://mailpit:8025/api/v1}")
    private String mailpitApiUrl;

    public LivePortalApiController(
        JdbcTemplate jdbc,
        DbAuditAndRlsSupport rlsAudit,
        PolicyEvaluator policyEvaluator,
        JavaMailSender mailSender,
        ObjectMapper objectMapper,
        ApprovalLineResolver approvalLineResolver
    ) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.policyEvaluator = policyEvaluator;
        this.mailSender = mailSender;
        this.objectMapper = objectMapper;
        this.approvalLineResolver = approvalLineResolver;
    }

    private static final Set<String> SECURITY_LEVELS = Set.of("PUBLIC", "INTERNAL", "CONFIDENTIAL");
    private static final Set<String> DECISION_TYPES = Set.of("APPROVE", "REJECT", "DELEGATE", "ARBITRARY");

    /** 로그인 사용자 정보 (서버가 계산한 법인/역할/접속망). 프론트는 이 값으로만 UI를 구성한다. */
    @GetMapping("/me")
    @RequireGroupwareAuthz(resource = "USER_PROFILE", action = "READ") // 활성 법인 격리 사전 검사 + 중앙 감사 로그(CENTRAL_AUDIT_LOG) 기록
    public Map<String, Object> me(AuthContext ctx, CsrfToken csrfToken) {
        if (csrfToken != null) csrfToken.getToken(); // XSRF-TOKEN 쿠키 발급 보장
        return Map.of(
            "userId", ctx.userId(),
            "activeCompany", ctx.activeCompanyCode(),
            "allowedCompanies", new TreeSet<>(ctx.allowedCompanies()),
            "deptId", ctx.activeDeptId(),
            "roles", new TreeSet<>(ctx.roles()),
            "employmentType", ctx.employmentType(),
            "internalNetwork", ctx.internalNetwork()
        );
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "UP", "db", one != null && one == 1 ? "POSTGRES_CONNECTED" : "ERROR", "utc", Instant.now().toString());
    }

    // 1. 전자결재 양식 (조회 + 관리자 동적 추가)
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
        authorizeResource(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", company));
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

    // 2. 전자결재 문서 (목록 / 기안 / 승인·반려·대결·전결 / PDF 출력 / 전자서명)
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
        String secLevel = String.valueOf(req.getOrDefault("securityLevel", "INTERNAL")).toUpperCase(Locale.ROOT);
        if (!SECURITY_LEVELS.contains(secLevel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 보안등급입니다.");
        }
        // 양식의 최소 보안등급보다 낮게 기안할 수 없다 (예: 설비투자 품의서를 PUBLIC으로 낮춰 노출하는 것 차단)
        String minSecLevel = String.valueOf(form.get("min_security_level"));
        if (securityRank(secLevel, 0) < securityRank(minSecLevel, 2)) {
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
        // 대외비 문서는 메일 본문에 내용을 싣지 않는다 (메일은 사내망/정규직 조건 밖으로 전달될 수 있음)
        String mailBody = "신규 결재 문서가 상신되었습니다.\n보안등급: " + secLevel
            + ("CONFIDENTIAL".equals(secLevel) ? "\n내용: [대외비] 그룹웨어에서 확인하세요." : "\n내용: " + content);
        // 결재 요청 알림은 계산된 1단계 결재자에게만 발송
        sendNotificationMailSilently(line.get(0).approverUserId() + "@company.local", "[결재 요청] " + docNo + " " + title, mailBody);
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
            "SELECT d.doc_no, d.company_code, d.status, d.current_step_order, d.security_level, f.workflow_type " +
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
        authorizeResource(ctx, "APPROVAL_DOC", "APPROVE", Map.of(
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
        String mailBody = "결재 처리 결과: " + stepStatus + "\n의견: " + comment;
        sendNotificationMailSilently("admin.kr@company.local", "[결재 " + nextStatus + "] " + doc.get("doc_no"), mailBody);
        return Map.of("docId", docId, "status", nextStatus, "stepStatus", stepStatus);
    }

    /** 대결 위임: 같은 법인, 활성, 유효기간 내, 위임 범위(agency_scope)가 문서 보안등급 이상인 경우만 인정 */
    private boolean hasValidAgency(String company, String granter, String agent, String docSecurityLevel) {
        List<String> scopes = jdbc.queryForList(
            "SELECT agency_scope FROM approval_agencies WHERE company_code = ? AND granter_user_id = ? AND agency_user_id = ? " +
            "AND active_yn = TRUE AND valid_from_utc <= NOW() AND valid_to_utc > NOW()",
            String.class, company, granter, agent
        );
        int required = securityRank(docSecurityLevel, 2);
        return scopes.stream().anyMatch(scope -> securityRank(scope, 0) >= required);
    }

    private static int securityRank(String level, int unknownRank) {
        if (level == null) return unknownRank;
        return switch (level.toUpperCase(Locale.ROOT)) {
            case "PUBLIC" -> 0;
            case "INTERNAL" -> 1;
            case "CONFIDENTIAL" -> 2;
            default -> unknownRank;
        };
    }

    /** DB에서 조회한 리소스 속성으로 정책을 재판정한다. 요청 본문 값은 넣지 않는다. */
    private void authorizeResource(AuthContext ctx, String resourceType, String action, Map<String, Object> attrs) {
        AuthzDecision decision = policyEvaluator.evaluate(ctx, resourceType, action, attrs);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
    }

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

        AuthzDecision decision = policyEvaluator.evaluate(ctx, "APPROVAL_DOC", "DOWNLOAD", Map.of(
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

    @PostMapping("/approvals/signatures")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> saveSignature(AuthContext ctx, @RequestBody Map<String, String> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String dataUrl = req.getOrDefault("imageBase64", "");
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(dataUrl.getBytes(StandardCharsets.UTF_8)));
        jdbc.update(
            "INSERT INTO user_signatures (user_id, company_code, mime_type, image_base64, sha256_checksum, updated_at_utc) " +
            "VALUES (?, ?, 'image/png', ?, ?, (NOW() AT TIME ZONE 'UTC')) " +
            "ON CONFLICT (user_id, company_code) DO UPDATE SET image_base64 = EXCLUDED.image_base64, sha256_checksum = EXCLUDED.sha256_checksum, updated_at_utc = EXCLUDED.updated_at_utc",
            ctx.userId(), ctx.activeCompanyCode(), dataUrl, checksum
        );
        rlsAudit.recordAudit(ctx, "approval-service", "SIGNATURE", ctx.userId(), "CREATE", "ALLOW");
        return Map.of("saved", true, "sha256Checksum", checksum);
    }

    @GetMapping("/approvals/signatures/me")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public Map<String, Object> getSignature(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT image_base64, sha256_checksum, updated_at_utc FROM user_signatures WHERE user_id = ? AND company_code = ?",
            ctx.userId(), ctx.activeCompanyCode()
        );
        return rows.isEmpty() ? Map.of("exists", false) : rows.get(0);
    }

    // 3. 게시판 (목록 + 관리자 동적 추가 + 게시글 CRUD + 비밀댓글 + 읽음확인)
    @GetMapping("/boards")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listBoards(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        // read_roles에 사용자 역할이 하나라도 있는 게시판만 노출 (SYSTEM_ADMIN은 전체)
        String roleCsv = roleCsv(ctx);
        return jdbc.queryForList(
            "SELECT board_id, company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt, " +
            "(write_roles && string_to_array(?, ',') OR ?) AS can_write " +
            "FROM board_masters WHERE active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "AND (read_roles && string_to_array(?, ',') OR ?) ORDER BY board_id ASC",
            roleCsv, isSystemAdmin(ctx), ctx.activeCompanyCode(), roleCsv, isSystemAdmin(ctx)
        );
    }

    @PostMapping("/admin/boards")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_MASTER", action = "ADMIN_MANAGE")
    public Map<String, Object> createBoard(AuthContext ctx, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        String company = String.valueOf(req.getOrDefault("companyCode", ctx.activeCompanyCode())).trim().toUpperCase(Locale.ROOT);
        authorizeResource(ctx, "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", company));
        String code = String.valueOf(req.get("boardCode")).toUpperCase();
        String name = String.valueOf(req.get("boardName"));
        String desc = String.valueOf(req.getOrDefault("description", company + " 법인 게시판"));
        boolean secret = Boolean.TRUE.equals(req.get("allowSecretComment"));
        boolean receipt = Boolean.TRUE.equals(req.get("trackReadReceipt"));
        String readRoles = validatedRoleCsv(req.get("readRoles"));
        String writeRoles = validatedRoleCsv(req.get("writeRoles"));

        Long boardId = jdbc.queryForObject(
            "INSERT INTO board_masters (company_code, board_code, board_name, description, read_roles, write_roles, allow_secret_comment, allow_attachment, track_read_receipt, created_by) " +
            "VALUES (?, ?, ?, ?, string_to_array(?, ','), string_to_array(?, ','), ?, TRUE, ?, ?) RETURNING board_id",
            Long.class, company, code, name, desc, readRoles, writeRoles, secret, receipt, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_MASTER", String.valueOf(boardId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("boardId", boardId, "companyCode", company, "boardCode", code, "boardName", name,
            "readRoles", List.of(readRoles.split(",")), "writeRoles", List.of(writeRoles.split(",")));
    }

    @GetMapping("/boards/{boardId}/posts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listPosts(AuthContext ctx, @PathVariable Long boardId) {
        rlsAudit.applyRls(ctx);
        requireVisibleBoard(ctx, boardId);
        boolean canViewConfidential = canViewConfidential(ctx);
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT post_id, board_id, company_code, author_user_id, title, content_html, security_level, is_pinned, created_at_utc " +
            "FROM board_posts WHERE board_id = ? AND company_code IN ('ALL', ?) ORDER BY is_pinned DESC, post_id DESC",
            boardId, ctx.activeCompanyCode()
        );
        for (Map<String, Object> post : posts) {
            Long postId = ((Number) post.get("post_id")).longValue();
            String postAuthor = String.valueOf(post.get("author_user_id"));

            // 대외비 게시글: 정규직 + 사내망이 아니면 본문을 내려보내지 않는다 (목록 제목만 노출)
            if ("CONFIDENTIAL".equals(String.valueOf(post.get("security_level"))) && !canViewConfidential) {
                post.put("content_html", CONFIDENTIAL_MASK);
            }

            List<Map<String, Object>> comments = jdbc.queryForList(
                "SELECT comment_id, author_user_id, content, is_secret, created_at_utc FROM board_comments WHERE post_id = ? ORDER BY comment_id ASC",
                postId
            );
            // 비밀댓글: 댓글 작성자·게시글 작성자·시스템 관리자만 내용 열람. 그 외에는 서버에서 내용을 지운다.
            for (Map<String, Object> c : comments) {
                if (Boolean.TRUE.equals(c.get("is_secret")) && !canReadSecretComment(ctx, String.valueOf(c.get("author_user_id")), postAuthor)) {
                    c.put("content", SECRET_COMMENT_MASK);
                    c.put("author_user_id", "익명");
                }
            }
            post.put("comments", comments);
            Integer readCount = jdbc.queryForObject("SELECT COUNT(*) FROM board_read_receipts WHERE post_id = ?", Integer.class, postId);
            post.put("readCount", readCount != null ? readCount : 0);
        }
        return posts;
    }

    @PostMapping("/boards/{boardId}/posts")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> createPost(AuthContext ctx, @PathVariable Long boardId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> board = requireVisibleBoard(ctx, boardId);
        // 게시판별 쓰기 역할(write_roles)이 없으면 403 (예: 공지 게시판은 HR_ADMIN만 작성)
        if (!Boolean.TRUE.equals(board.get("can_write"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 게시판에 글을 쓸 권한이 없습니다.");
        }
        String targetCompany = String.valueOf(board.get("company_code"));
        // 전사 공통(ALL) 게시판 글쓰기는 SYSTEM_ADMIN만 (정책 엔진의 ALL 쓰기 규칙)
        authorizeResource(ctx, "BOARD_POST", "CREATE", Map.of("company_code", targetCompany));
        boolean canPin = ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"));
        String postSecLevel = String.valueOf(req.getOrDefault("securityLevel", "INTERNAL")).toUpperCase(Locale.ROOT);
        if (!SECURITY_LEVELS.contains(postSecLevel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 보안등급입니다.");
        }

        Long postId = jdbc.queryForObject(
            "INSERT INTO board_posts (board_id, company_code, dept_id, author_user_id, title, content_html, security_level, is_pinned) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING post_id",
            Long.class, boardId, targetCompany, ctx.activeDeptId(), ctx.userId(),
            String.valueOf(req.get("title")), String.valueOf(req.getOrDefault("content", "")),
            postSecLevel, canPin && Boolean.TRUE.equals(req.get("isPinned"))
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_POST", String.valueOf(postId), "CREATE", "ALLOW");
        return Map.of("postId", postId);
    }

    @PostMapping("/boards/posts/{postId}/comments")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> addComment(AuthContext ctx, @PathVariable Long postId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        // 활성 법인(또는 전사 공통) 게시판의 게시글에만 댓글 허용 — 타 법인 게시글은 존재 여부도 노출하지 않음(404)
        Map<String, Object> post = requireVisiblePost(ctx, postId);
        boolean secret = Boolean.TRUE.equals(req.get("isSecret"));
        if (secret && !Boolean.TRUE.equals(post.get("allow_secret_comment"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 게시판은 비밀댓글을 허용하지 않습니다.");
        }
        Object rawContent = req.get("content");
        if (rawContent == null || String.valueOf(rawContent).isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "댓글 내용이 필요합니다.");
        }
        Long cid = jdbc.queryForObject(
            "INSERT INTO board_comments (post_id, company_code, author_user_id, content, is_secret) VALUES (?, ?, ?, ?, ?) RETURNING comment_id",
            Long.class, postId, ctx.activeCompanyCode(), ctx.userId(), String.valueOf(rawContent), secret
        );
        // 댓글 작성(비밀댓글 포함) 변경 이력을 같은 트랜잭션으로 감사 기록 — 댓글 저장과 원자적으로 커밋
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_COMMENT", String.valueOf(cid), "CREATE", "ALLOW");
        return Map.of("commentId", cid);
    }

    @PostMapping("/boards/posts/{postId}/read")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public Map<String, Object> markRead(AuthContext ctx, @PathVariable Long postId) {
        rlsAudit.applyRls(ctx);
        requireVisiblePost(ctx, postId); // 타 법인 게시글 읽음 처리 차단
        jdbc.update(
            "INSERT INTO board_read_receipts (post_id, user_id, company_code) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            postId, ctx.userId(), ctx.activeCompanyCode()
        );
        return Map.of("read", true);
    }

    // 4. 이메일 (Mailpit 실제 SMTP 발송 + Mailpit REST API 실시간 받은편지함 조회)
    @GetMapping("/mail/inbox")
    @RequireGroupwareAuthz(resource = "MAIL", action = "READ")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listMailpitMessages(AuthContext ctx) {
        // 로그인 사용자 주소로 수신된 메일만 조회한다 (Mailpit 검색 API의 to: 필터 + 서버 측 재확인).
        // 이전에는 Mailpit 전체 메일을 그대로 반환해 타인 메일이 노출됐다.
        String myAddress = mailAddressOf(ctx);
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

    private static String mailAddressOf(AuthContext ctx) {
        return ctx.userId() + "@company.local";
    }

    @PostMapping("/mail/send")
    @Transactional
    @RequireGroupwareAuthz(resource = "MAIL", action = "CREATE")
    public Map<String, Object> sendMail(AuthContext ctx, @RequestBody Map<String, String> req) {
        rlsAudit.applyRls(ctx);
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(mailAddressOf(ctx)); // 발신자는 로그인 사용자로 고정
        msg.setTo(req.get("to"));
        msg.setSubject(req.get("subject"));
        msg.setText(req.getOrDefault("body", ""));
        mailSender.send(msg);
        rlsAudit.recordAudit(ctx, "mail-service", "MAIL", req.get("to"), "CREATE", "ALLOW");
        return Map.of("sent", true, "provider", "mailpit-smtp");
    }

    // 5. 중앙 감사 로그 조회 (관리자 전용)
    @GetMapping("/admin/audit-logs")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> listAuditLogs(AuthContext ctx) {
        rlsAudit.applyRls(ctx); // RLS로 활성 법인 감사로그만 조회
        return jdbc.queryForList(
            "SELECT audit_id, occurred_utc, actor_user_id, company_code, source_ip, service_name, resource_type, resource_id, action_code, decision " +
            "FROM central_audit_logs ORDER BY audit_id DESC LIMIT 30"
        );
    }

    private static final String SECRET_COMMENT_MASK = "비밀 댓글입니다.";
    private static final String CONFIDENTIAL_MASK = "[대외비] 정규직 + 사내망/VPN 접속 시에만 본문을 열람할 수 있습니다.";

    /** 활성 법인 또는 전사 공통(ALL)의 활성 게시판인지 확인. 아니면 404 */
    private Map<String, Object> requireVisibleBoard(AuthContext ctx, Long boardId) {
        List<Map<String, Object>> boards = jdbc.queryForList(
            "SELECT board_id, company_code, allow_secret_comment, " +
            "(write_roles && string_to_array(?, ',') OR ?) AS can_write FROM board_masters " +
            "WHERE board_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "AND (read_roles && string_to_array(?, ',') OR ?)",
            roleCsv(ctx), isSystemAdmin(ctx), boardId, ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (boards.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시판을 찾을 수 없습니다.");
        }
        return boards.get(0);
    }

    /** 활성 법인(또는 ALL) 게시판에 속한, 활성 법인(또는 ALL) 게시글인지 확인. 아니면 404 */
    private Map<String, Object> requireVisiblePost(AuthContext ctx, Long postId) {
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT p.post_id, p.board_id, p.company_code, p.author_user_id, m.allow_secret_comment " +
            "FROM board_posts p JOIN board_masters m ON m.board_id = p.board_id AND m.active_yn = TRUE " +
            "WHERE p.post_id = ? AND p.company_code IN ('ALL', ?) AND m.company_code IN ('ALL', ?) " +
            "AND (m.read_roles && string_to_array(?, ',') OR ?)",
            postId, ctx.activeCompanyCode(), ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (posts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        return posts.get(0);
    }

    /** 게시판 역할 지정에 허용되는 값 (임의 문자열 저장 차단) */
    private static final Set<String> BOARD_ROLE_VALUES = Set.of("EMPLOYEE", "DEPT_HEAD", "ENTITY_HEAD", "HR_ADMIN", "SYSTEM_ADMIN");

    /** 사용자 역할을 PostgreSQL string_to_array 입력용 CSV로 변환 (역할 값은 서버가 계산한 것만 사용) */
    private static String roleCsv(AuthContext ctx) {
        return String.join(",", new TreeSet<>(ctx.roles()));
    }

    private static boolean isSystemAdmin(AuthContext ctx) {
        return ctx.hasAnyRole(List.of("SYSTEM_ADMIN"));
    }

    /** 요청의 역할 목록을 허용 값으로만 검증. 비어 있으면 EMPLOYEE(전 임직원) */
    private static String validatedRoleCsv(Object raw) {
        if (raw == null) return "EMPLOYEE";
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "역할 목록은 비어 있지 않은 배열이어야 합니다.");
        }
        Set<String> roles = new TreeSet<>();
        for (Object r : list) {
            String role = String.valueOf(r).trim().toUpperCase(Locale.ROOT);
            if (!BOARD_ROLE_VALUES.contains(role)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 게시판 역할입니다: " + role);
            }
            roles.add(role);
        }
        return String.join(",", roles);
    }

    /** 비밀댓글 열람 가능자: 댓글 작성자, 게시글 작성자, 시스템 관리자 */
    private static boolean canReadSecretComment(AuthContext ctx, String commentAuthor, String postAuthor) {
        return ctx.userId().equals(commentAuthor)
            || ctx.userId().equals(postAuthor)
            || ctx.hasAnyRole(List.of("SYSTEM_ADMIN"));
    }

    /** 대외비 열람 환경 조건 (정책 엔진의 ABAC_CONFIDENTIAL_ENV 규칙과 동일) */
    private static boolean canViewConfidential(AuthContext ctx) {
        return "REGULAR".equalsIgnoreCase(ctx.employmentType()) && ctx.internalNetwork();
    }

    private void sendNotificationMailSilently(String to, String subject, String body) {
        try {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setFrom("approval-bot@company.local");
            msg.setTo(to);
            msg.setSubject(subject);
            msg.setText(body);
            mailSender.send(msg);
        } catch (Exception ignored) {}
    }
}
