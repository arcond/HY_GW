package com.groupware.runtime.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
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

import java.io.ByteArrayOutputStream;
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
    private final RestClient restClient = RestClient.create();

    @Value("${groupware.mailpit.api-url:http://mailpit:8025/api/v1}")
    private String mailpitApiUrl;

    public LivePortalApiController(
        JdbcTemplate jdbc,
        DbAuditAndRlsSupport rlsAudit,
        PolicyEvaluator policyEvaluator,
        JavaMailSender mailSender,
        ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.policyEvaluator = policyEvaluator;
        this.mailSender = mailSender;
        this.objectMapper = objectMapper;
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
        Integer usableForm = jdbc.queryForObject(
            "SELECT COUNT(*) FROM approval_form_templates WHERE form_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            Integer.class, formId, ctx.activeCompanyCode()
        );
        if (usableForm == null || usableForm == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재 법인에서 사용할 수 없는 결재 양식입니다.");
        }
        String title = String.valueOf(req.get("title"));
        String content = String.valueOf(req.getOrDefault("content", ""));
        String secLevel = String.valueOf(req.getOrDefault("securityLevel", "INTERNAL")).toUpperCase(Locale.ROOT);
        if (!SECURITY_LEVELS.contains(secLevel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 보안등급입니다.");
        }
        String docNo = ctx.activeCompanyCode() + "-2026-" + String.format("%05d", (int) (System.currentTimeMillis() % 100000));
        String payloadJson = objectMapper.writeValueAsString(Map.of("content", content));

        Long docId = jdbc.queryForObject(
            "INSERT INTO approval_documents (doc_no, company_code, dept_id, form_id, drafter_user_id, title, payload_json, security_level, status, current_step_order) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'IN_PROGRESS', 1) RETURNING doc_id",
            Long.class, docNo, ctx.activeCompanyCode(), ctx.activeDeptId(), formId, ctx.userId(), title, payloadJson, secLevel
        );

        jdbc.update(
            "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, decision_status) VALUES (?, ?, 1, 'admin.kr', 'APPROVAL', 'PENDING')",
            docId, ctx.activeCompanyCode()
        );
        jdbc.update(
            "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, decision_status) VALUES (?, ?, 2, 'ceo.kr', 'APPROVAL', 'PENDING')",
            docId, ctx.activeCompanyCode()
        );
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) VALUES (?, ?, ?, 'SUBMIT', 0, 'DRAFT', 'IN_PROGRESS', '신규 기안 상신')",
            docId, ctx.activeCompanyCode(), ctx.userId()
        );

        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "CREATE", "ALLOW");
        String mailBody = "신규 결재 문서가 상신되었습니다.\n보안등급: " + secLevel + "\n내용: " + content;
        sendNotificationMailSilently("admin.kr@company.local", "[결재 요청] " + docNo + " " + title, mailBody);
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
        return jdbc.queryForList(
            "SELECT board_id, company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt " +
            "FROM board_masters WHERE active_yn = TRUE AND company_code IN ('ALL', ?) ORDER BY board_id ASC",
            ctx.activeCompanyCode()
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

        Long boardId = jdbc.queryForObject(
            "INSERT INTO board_masters (company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt, created_by) " +
            "VALUES (?, ?, ?, ?, ?, TRUE, ?, ?) RETURNING board_id",
            Long.class, company, code, name, desc, secret, receipt, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_MASTER", String.valueOf(boardId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("boardId", boardId, "companyCode", company, "boardCode", code, "boardName", name);
    }

    @GetMapping("/boards/{boardId}/posts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listPosts(AuthContext ctx, @PathVariable Long boardId) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT post_id, board_id, company_code, author_user_id, title, content_html, security_level, is_pinned, created_at_utc " +
            "FROM board_posts WHERE board_id = ? AND company_code IN ('ALL', ?) ORDER BY is_pinned DESC, post_id DESC",
            boardId, ctx.activeCompanyCode()
        );
        for (Map<String, Object> post : posts) {
            Long postId = ((Number) post.get("post_id")).longValue();
            post.put("comments", jdbc.queryForList(
                "SELECT comment_id, author_user_id, content, is_secret, created_at_utc FROM board_comments WHERE post_id = ? ORDER BY comment_id ASC",
                postId
            ));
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
        List<String> boardCompanies = jdbc.queryForList(
            "SELECT company_code FROM board_masters WHERE board_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            String.class, boardId, ctx.activeCompanyCode()
        );
        if (boardCompanies.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시판을 찾을 수 없습니다.");
        }
        String targetCompany = boardCompanies.get(0);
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
        Long cid = jdbc.queryForObject(
            "INSERT INTO board_comments (post_id, company_code, author_user_id, content, is_secret) VALUES (?, ?, ?, ?, ?) RETURNING comment_id",
            Long.class, postId, ctx.activeCompanyCode(), ctx.userId(),
            String.valueOf(req.get("content")), Boolean.TRUE.equals(req.get("isSecret"))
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
        try {
            Map<String, Object> res = restClient.get().uri(mailpitApiUrl + "/messages").retrieve().body(Map.class);
            if (res != null && res.get("messages") instanceof List<?> list) {
                return (List<Map<String, Object>>) list;
            }
        } catch (Exception ignored) {}
        return List.of();
    }

    @PostMapping("/mail/send")
    @Transactional
    @RequireGroupwareAuthz(resource = "MAIL", action = "CREATE")
    public Map<String, Object> sendMail(AuthContext ctx, @RequestBody Map<String, String> req) {
        rlsAudit.applyRls(ctx);
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(ctx.userId() + "@company.local");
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
