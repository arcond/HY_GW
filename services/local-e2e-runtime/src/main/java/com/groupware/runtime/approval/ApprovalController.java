package com.groupware.runtime.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.function.Function;

/**
 * [전자결재] 양식 조회·관리자 추가, 문서 목록·기안·승인/반려/대결/전결, PDF 출력
 * - 보안 의도: 결재선은 서버가 계산하고(ApprovalLineResolver), 처리·다운로드 권한은
 *   DB에서 조회한 결재자·보안등급으로 다시 판정한다.
 */
@RestController
@RequestMapping("/bff/v1")
public class ApprovalController {

    private static final Set<String> DECISION_TYPES = Set.of("APPROVE", "REJECT", "DELEGATE", "ARBITRARY");
    /** 공문 수신 부서 수 상한 */
    static final int MAX_RECEIVER_DEPTS = 10;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final NotificationMailer mailer;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver approvalLineResolver;
    private final ApprovalLookupController lookups;

    public ApprovalController(
        JdbcTemplate jdbc,
        DbAuditAndRlsSupport rlsAudit,
        ResourceAuthorizer authorizer,
        NotificationMailer mailer,
        ObjectMapper objectMapper,
        ApprovalLineResolver approvalLineResolver,
        ApprovalLookupController lookups
    ) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.mailer = mailer;
        this.objectMapper = objectMapper;
        this.approvalLineResolver = approvalLineResolver;
        this.lookups = lookups;
    }

    // ── 결재 양식 ─────────────────────────────────────────────

    @GetMapping("/approvals/forms")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> listApprovalForms(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        // 분류(양식 선택 창의 트리)와 구조화 입력 정의(schema_json: fields·retentionYears·notes)도 함께 내려준다
        return jdbc.queryForList(
            "SELECT f.form_id, f.company_code, f.form_code, f.form_name, f.workflow_type, f.min_security_level, f.created_at_utc, f.current_version_id, " +
            "f.default_steps_json::text AS default_steps_json, f.schema_json::text AS schema_json, f.allow_trailing_agreement, " +
            "c.category_name, c.sort_order AS category_sort " +
            "FROM approval_form_templates f JOIN approval_form_categories c ON c.category_id = f.category_id " +
            "WHERE f.active_yn = TRUE AND f.company_code IN ('ALL', ?) ORDER BY c.sort_order, f.form_name, f.form_id",
            ctx.activeCompanyCode()
        );
    }

    /** 양식 디자이너의 분류 선택용: 전사(ALL)와 현재 법인의 활성 분류 */
    @GetMapping("/admin/approval-form-categories")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> listApprovalFormCategories(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", ctx.activeCompanyCode()));
        return jdbc.queryForList(
            "SELECT category_code AS \"categoryCode\", category_name AS \"categoryName\", sort_order AS \"sortOrder\" " +
            "FROM approval_form_categories WHERE active_yn = TRUE AND company_code IN ('ALL', ?) ORDER BY sort_order, category_code",
            ctx.activeCompanyCode()
        );
    }

    /** categoryCode → category_id. 양식의 법인 또는 ALL 의 활성 분류만 허용 */
    private Long categoryId(String company, Object code) {
        List<Long> ids = jdbc.queryForList(
            "SELECT category_id FROM approval_form_categories WHERE category_code = ? AND active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "ORDER BY (company_code = ?) DESC LIMIT 1",
            Long.class, String.valueOf(code).trim().toUpperCase(Locale.ROOT), company, company
        );
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "존재하지 않는 양식 분류입니다.");
        return ids.get(0);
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

        String schemaJson = req.get("schema") != null
            ? objectMapper.writeValueAsString(ApprovalFormFields.validateDefinitions(objectMapper.valueToTree(req.get("schema"))))
            : objectMapper.writeValueAsString(Map.of("fields", List.of("title", "content")));
        Long categoryId = req.get("categoryCode") != null ? categoryId(company, req.get("categoryCode")) : Long.valueOf(1);
        // 기본 결재선: 역할 또는 특정인 (없으면 부서장 1단계)
        String stepsJson = objectMapper.writeValueAsString(approvalLineResolver.normalizeTemplateSteps(company, req.get("defaultSteps")));

        // 결재 뒤 합의 허용: 디자이너 모달에서 새 양식을 한 번에 만들 때도 받는다 (없으면 기존처럼 FALSE)
        boolean trailing = Boolean.TRUE.equals(req.get("allowTrailingAgreement"));
        Long formId = jdbc.queryForObject(
            "INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by, allow_trailing_agreement, updated_by, updated_at_utc) " +
            "VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, now()) RETURNING form_id",
            Long.class, categoryId, company, formCode, formName, wfType, schemaJson, stepsJson, minSec, ctx.userId(), trailing, ctx.userId()
        );
        // 정의는 버전으로도 남긴다 (version 1 게시, current 지정)
        ApprovalFormVersionController.publishSchema(jdbc, formId, schemaJson, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", String.valueOf(formId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("formId", formId, "companyCode", company, "formCode", formCode, "formName", formName, "workflowType", wfType, "minSecurityLevel", minSec,
            "allowTrailingAgreement", trailing);
    }

    /** 양식 수정: 이름·워크플로·최소 보안등급·기본 결재선·사용 여부. 양식의 법인 기준으로 관리 권한을 판정한다 */
    @PutMapping("/admin/approval-forms/{formId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> updateApprovalForm(AuthContext ctx, @PathVariable Long formId, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> forms = jdbc.queryForList(
            "SELECT company_code, form_name, workflow_type, min_security_level, active_yn, category_id, schema_json::text AS schema_json, default_steps_json::text AS default_steps_json, allow_trailing_agreement, current_version_id " +
            "FROM approval_form_templates WHERE form_id = ? AND company_code IN ('ALL', ?) FOR UPDATE",
            formId, ctx.activeCompanyCode()
        );
        if (forms.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 양식을 찾을 수 없습니다.");
        }
        Map<String, Object> form = forms.get(0);
        String company = String.valueOf(form.get("company_code"));
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", company));
        String formName = req.get("formName") instanceof String s && !s.isBlank() ? s.trim() : String.valueOf(form.get("form_name"));
        String wfType = req.get("workflowType") instanceof String s && !s.isBlank() ? s.trim() : String.valueOf(form.get("workflow_type"));
        String minSec = req.get("minSecurityLevel") != null ? SecurityLevels.requireValid(req.get("minSecurityLevel")) : String.valueOf(form.get("min_security_level"));
        boolean active = req.get("active") instanceof Boolean b ? b : Boolean.TRUE.equals(form.get("active_yn"));
        // 가져온 양식(게시 버전 없음)은 초안을 게시하기 전에는 사용으로 바꿀 수 없다 (빈 정의로 기안되는 것 방지).
        // 이미 사용 중인 옛 양식(버전 없이 시드된 양식)의 다른 항목 저장은 막지 않는다
        if (Boolean.TRUE.equals(req.get("active")) && !Boolean.TRUE.equals(form.get("active_yn"))
            && form.get("current_version_id") == null && req.get("schema") == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "게시된 버전이 없는 양식은 사용할 수 없습니다. 디자이너에서 초안을 먼저 게시하세요.");
        }
        String stepsJson = req.containsKey("defaultSteps")
            ? objectMapper.writeValueAsString(approvalLineResolver.normalizeTemplateSteps(company, req.get("defaultSteps")))
            : String.valueOf(form.get("default_steps_json"));
        String schemaJson = req.get("schema") != null
            ? objectMapper.writeValueAsString(ApprovalFormFields.validateDefinitions(objectMapper.valueToTree(req.get("schema"))))
            : String.valueOf(form.get("schema_json"));
        Object categoryId = req.get("categoryCode") != null ? categoryId(company, req.get("categoryCode")) : form.get("category_id");
        // 결재선이 합의로 끝나도 되는지 (예: 부서장 결재 → 총무팀 합의). 없으면 기존 값 유지
        boolean trailing = req.get("allowTrailingAgreement") instanceof Boolean b ? b : Boolean.TRUE.equals(form.get("allow_trailing_agreement"));
        jdbc.update(
            "UPDATE approval_form_templates SET form_name = ?, workflow_type = ?, min_security_level = ?, active_yn = ?, default_steps_json = ?::jsonb, " +
            "schema_json = ?::jsonb, category_id = ?, allow_trailing_agreement = ?, updated_by = ?, updated_at_utc = now() WHERE form_id = ?",
            formName, wfType, minSec, active, stepsJson, schemaJson, categoryId, trailing, ctx.userId(), formId
        );
        // 기존 양식 화면에서 정의를 바꾸면 새 게시 버전으로 남긴다 (진행 중 문서는 저장 시점 스냅샷을 계속 쓴다)
        if (req.get("schema") != null) ApprovalFormVersionController.publishSchema(jdbc, formId, schemaJson, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", String.valueOf(formId), "ADMIN_MANAGE", "ALLOW");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("formId", formId);
        out.put("formName", formName);
        out.put("workflowType", wfType);
        out.put("minSecurityLevel", minSec);
        out.put("active", active);
        out.put("allowTrailingAgreement", trailing);
        out.put("defaultSteps", objectMapper.readValue(stepsJson, List.class));
        return out;
    }

    // ── 결재 문서 ─────────────────────────────────────────────

    // ── 결재 문서함 ───────────────────────────────────────────

    /** 순서 있는 결재선 단계 (참조·열람·부서 참조·후결은 순서 밖) */
    static final String LINE_STEP = "s.step_type IN ('APPROVAL','AGREEMENT')";
    /** 열람자·후결자는 최종 승인 뒤에만 문서에 관여한 것으로 본다 */
    private static final String VISIBLE_STEP = "(s.step_type NOT IN ('VIEWER','POST_APPROVAL') OR d.status = 'APPROVED')";
    /** 공문 수신 부서가 문서를 볼 수 있는 수신 상태 (WAITING·CANCELLED 는 아직/더 이상 수신 아님) */
    private static final String OPEN_RECEIPT = "r.status IN ('RECEIVED','ASSIGNED','DONE')";
    private static final String SUBMITTED = "d.status NOT IN ('DRAFT','DISCARDED')";

    /**
     * 문서함별 조건 (모두 활성 법인 + 본인이 관여한 문서만).
     * - TODO      결재 대기: 진행 중이고 현재 단계가 내 차례(지정자 또는 유효 대결자)
     * - UPCOMING  결재 예정: 진행 중이고 내 단계가 아직 오지 않음
     * - DRAFTED   기안 문서함: 내가 상신한 문서
     * - TEMP      임시 저장: 내가 임시 저장한 문서 (상신 전)
     * - DECIDED   결재 문서함: 내가 결재·합의·대결한 문서
     * - REFERENCE 참조/열람 문서함: 내가 참조자, 최종 승인된 문서의 열람자, 또는 내 활성 부서가 참조 부서
     * - RECEIVED  결재 수신함: 최종 승인된 공문 중 내 활성 부서가 수신처
     * - ALL       위 전체 (관여 문서, 임시 저장 제외)
     * - DEPT_DONE 부서 기안 완료함: 내 활성 부서에서 기안해 최종 승인된 문서 (대외비는 관여자 아니면 가려짐)
     * 같은 법인이라도 관여하지 않은 문서는 목록에 나오지 않는다 (제목·내용 노출 차단).
     * TODO 에는 최종 승인 뒤 내 후결 차례인 문서도 들어간다.
     */
    static final Map<String, String> BOX_CONDITIONS = Map.of(
        "TODO", "((d.status = 'IN_PROGRESS' AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND " + LINE_STEP + " AND s.step_order = d.current_step_order AND s.decision_status = 'PENDING' " +
            "AND (s.approver_user_id = :me OR s.approver_user_id IN (SELECT g.granter_user_id FROM approval_agencies g " +
            "WHERE g.company_code = d.company_code AND g.agency_user_id = :me AND g.active_yn = TRUE " +
            "AND g.valid_from_utc <= NOW() AND g.valid_to_utc > NOW())))) " +
            "OR (d.status = 'APPROVED' AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type = 'POST_APPROVAL' AND s.decision_status = 'PENDING' AND s.approver_user_id = :me)))",
        "RECEIVED", "d.status = 'APPROVED' AND EXISTS (SELECT 1 FROM approval_receipts r WHERE r.doc_id = d.doc_id " +
            "AND r.receiver_dept_id = :dept AND " + OPEN_RECEIPT + ")",
        "UPCOMING", "d.status = 'IN_PROGRESS' AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND " + LINE_STEP + " AND s.approver_user_id = :me AND s.decision_status = 'PENDING' " +
            "AND s.step_order > d.current_step_order)",
        "DRAFTED", "d.drafter_user_id = :me AND " + SUBMITTED,
        "TEMP", "d.drafter_user_id = :me AND d.status = 'DRAFT'",
        "DEPT_DONE", "d.status = 'APPROVED' AND d.dept_id = :dept",
        "DECIDED", "EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id AND " + LINE_STEP + " " +
            "AND s.decision_status <> 'PENDING' AND (s.approver_user_id = :me OR s.acted_by_user_id = :me))",
        "REFERENCE", "(EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type IN ('REFERENCE','VIEWER') AND " + VISIBLE_STEP + " AND s.approver_user_id = :me) " +
            "OR (" + SUBMITTED + " AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type = 'DEPT_REFERENCE' AND s.target_dept_id = :dept)))",
        "ALL", SUBMITTED + " AND (d.drafter_user_id = :me OR EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND " + VISIBLE_STEP + " AND (s.approver_user_id = :me OR s.acted_by_user_id = :me)))"
    );

    @GetMapping("/approvals/documents")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> listApprovalDocs(AuthContext ctx, @RequestParam(defaultValue = "ALL") String box) {
        rlsAudit.applyRls(ctx);
        String condition = BOX_CONDITIONS.get(box.trim().toUpperCase(Locale.ROOT));
        if (condition == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "알 수 없는 문서함입니다: " + box);
        }
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT d.doc_id, d.doc_no, d.company_code, d.dept_id, d.form_id, f.form_name, d.drafter_user_id, d.title, " +
            "d.payload_json::text AS payload_json, d.security_level, d.status, d.is_urgent, d.current_step_order, d.created_at_utc, d.completed_at_utc, " +
            "d.status_changed_at, d.due_at, d.origin_doc_id, d.doc_kind, d.is_public, d.retention_years, " +
            // 실제 적용 보존연한: 문서 값이 없으면 양식 기본값 (양식 정의 검증에서 정수만 받는다)
            "COALESCE(d.retention_years, (f.schema_json->>'retentionYears')::int) AS effective_retention_years, " +
            "u.full_name AS drafter_name, u.position_title AS drafter_title, dd.dept_name " +
            "FROM approval_documents d JOIN approval_form_templates f ON d.form_id = f.form_id " +
            "LEFT JOIN erp_users u ON u.user_id = d.drafter_user_id LEFT JOIN erp_departments dd ON dd.dept_id = d.dept_id " +
            "WHERE d.company_code = ? AND " + bindSql(condition) + " ORDER BY d.doc_id DESC LIMIT 200",
            bindArgs(ctx, condition)
        );
        for (Map<String, Object> doc : docs) {
            Long docId = ((Number) doc.get("doc_id")).longValue();
            List<Map<String, Object>> steps = jdbc.queryForList(
                "SELECT s.step_order, s.approver_user_id, s.acted_by_user_id, s.step_type, s.decision_status, s.comment, s.decided_at_utc, " +
                "s.target_dept_id, (SELECT td.dept_name FROM erp_departments td WHERE td.dept_id = s.target_dept_id) AS target_dept_name, s.due_at, " +
                "u.full_name AS approver_name, u.position_title AS approver_title, " +
                // 결재자 소속 (현재 유효한 배정, 주 소속 먼저) — 결재란·결재선 패널 표시용
                "(SELECT ed.dept_name FROM user_dept_assignments a JOIN erp_departments ed ON ed.dept_id = a.dept_id " +
                "  WHERE a.user_id = s.approver_user_id AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
                "  ORDER BY a.is_primary DESC, a.dept_id LIMIT 1) AS approver_dept " +
                "FROM approval_line_steps s LEFT JOIN erp_users u ON u.user_id = s.approver_user_id " +
                "WHERE s.doc_id = ? ORDER BY s.step_order ASC, s.step_id ASC",
                docId
            );
            doc.put("steps", steps);
            // 처리 기한·체류시간·지연 판정 (조회 시 계산, 저장하지 않음)
            ApprovalTimeline.Delay delay = ApprovalTimeline.delay(
                String.valueOf(doc.get("status")), doc.get("status_changed_at"), doc.get("due_at"), Instant.now());
            doc.put("delay", delay.name());
            doc.put("dwell_hours", ApprovalTimeline.dwellHours(doc.get("status_changed_at"), Instant.now()));
            if ("OUTBOUND".equals(doc.get("doc_kind"))) {
                doc.put("receipts", jdbc.queryForList(
                    "SELECT r.receipt_id, r.receiver_dept_id, dd.dept_name AS receiver_dept_name, r.status, r.assignee_user_id, " +
                    "au.full_name AS assignee_name, r.received_at_utc FROM approval_receipts r " +
                    "LEFT JOIN erp_departments dd ON dd.dept_id = r.receiver_dept_id LEFT JOIN erp_users au ON au.user_id = r.assignee_user_id " +
                    "WHERE r.doc_id = ? AND r.status <> 'CANCELLED' ORDER BY r.receipt_id", docId));
            }
            // 관여자라도 대외비 조건(정규직 + 사내망)을 벗어나면 제목·내용·의견을 가린다
            AuthzDecision view = authorizer.evaluate(ctx, "APPROVAL_DOC", "READ", Map.of(
                "company_code", doc.get("company_code"),
                "security_level", String.valueOf(doc.get("security_level")),
                "authorized_user_ids", participants(jdbc, ctx, doc, steps),
                "resource_id", String.valueOf(docId)
            ));
            // v2 양식 문서: 내 단계에서 숨김인 항목은 응답에서 뺀다. 지금 내가 결재하며 고칠 수 있는 항목 목록을 준다
            List<String> editable = new ArrayList<>();
            doc.put("payload_json", visiblePayload(ctx, doc, steps, editable));
            doc.put("editable_fields", editable);
            doc.put("masked", !view.allowed());
            doc.put("attachments", !view.allowed() ? List.of() : jdbc.queryForList(
                "SELECT file_id, original_name, file_size_bytes FROM approval_attachments WHERE doc_id = ? ORDER BY file_id", docId));
            if (!view.allowed()) {
                doc.put("title", "[대외비 문서]");
                doc.put("payload_json", "{}");
                steps.forEach(s -> s.put("comment", null));
            }
        }
        return docs;
    }

    /** 문서함 배지용 건수 (결재 대기, 결재 예정, 안 읽은 참조, 진행 중인 내 기안) */
    @GetMapping("/approvals/inbox/counts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public Map<String, Object> inboxCounts(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("todo", countBox(ctx, BOX_CONDITIONS.get("TODO")));
        out.put("upcoming", countBox(ctx, BOX_CONDITIONS.get("UPCOMING")));
        out.put("referenceUnread", countBox(ctx, "(EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type IN ('REFERENCE','VIEWER') AND " + VISIBLE_STEP + " AND s.approver_user_id = :me AND s.decision_status = 'UNREAD') " +
            "OR (" + SUBMITTED + " AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type = 'DEPT_REFERENCE' AND s.target_dept_id = :dept AND s.decision_status = 'UNREAD')))"));
        out.put("temp", countBox(ctx, BOX_CONDITIONS.get("TEMP")));
        out.put("draftedInProgress", countBox(ctx, "d.status = 'IN_PROGRESS' AND d.drafter_user_id = :me"));
        out.put("received", countBox(ctx, "d.status = 'APPROVED' AND EXISTS (SELECT 1 FROM approval_receipts r WHERE r.doc_id = d.doc_id " +
            "AND r.receiver_dept_id = :dept AND r.status = 'RECEIVED')"));
        out.put("postApproval", countBox(ctx, "d.status = 'APPROVED' AND EXISTS (SELECT 1 FROM approval_line_steps s WHERE s.doc_id = d.doc_id " +
            "AND s.step_type = 'POST_APPROVAL' AND s.decision_status = 'PENDING' AND s.approver_user_id = :me)"));
        return out;
    }

    private long countBox(AuthContext ctx, String condition) {
        Long n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM approval_documents d WHERE d.company_code = ? AND " + bindSql(condition),
            Long.class, bindArgs(ctx, condition)
        );
        return n == null ? 0 : n;
    }

    // 조건 문자열은 서버 상수이고, 사용자 값(:me 사용자 ID, :dept 활성 부서)은 바인딩 파라미터로만 넣는다
    private static final java.util.regex.Pattern BIND = java.util.regex.Pattern.compile(":me|:dept");

    static String bindSql(String condition) {
        return BIND.matcher(condition).replaceAll("?");
    }

    static Object[] bindArgs(AuthContext ctx, String condition) {
        List<Object> args = new ArrayList<>();
        args.add(ctx.activeCompanyCode());
        java.util.regex.Matcher m = BIND.matcher(condition);
        while (m.find()) args.add(":me".equals(m.group()) ? ctx.userId() : ctx.activeDeptId());
        return args.toArray();
    }

    /** 같은 부서 구성원은 부서 기안 완료함의 완료 문서(대외비 제외)를 관여자처럼 내려받을 수 있다 */
    static boolean isDeptReader(AuthContext ctx, Map<String, Object> doc) {
        return "APPROVED".equals(String.valueOf(doc.get("status")))
            && !"CONFIDENTIAL".equals(String.valueOf(doc.get("security_level")))
            && ctx.activeDeptId() != null && ctx.activeDeptId().equals(String.valueOf(doc.get("dept_id")));
    }

    /** 참조자(또는 최종 승인 뒤 열람자)가 문서를 열면 읽음으로 표시한다 (본인 행만, 결재 권한과 무관) */
    @PostMapping("/approvals/documents/{docId}/read")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public Map<String, Object> markReferenceRead(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        int updated = jdbc.update(
            "UPDATE approval_line_steps s SET decision_status = 'READ', decided_at_utc = (NOW() AT TIME ZONE 'UTC') " +
            "WHERE s.doc_id = ? AND s.company_code = ? AND s.approver_user_id = ? AND s.decision_status = 'UNREAD' " +
            "AND (s.step_type = 'REFERENCE' OR (s.step_type = 'VIEWER' AND EXISTS (SELECT 1 FROM approval_documents d " +
            "WHERE d.doc_id = s.doc_id AND d.status = 'APPROVED')))",
            docId, ctx.activeCompanyCode(), ctx.userId()
        );
        // 부서 참조: 그 부서원 중 첫 열람자를 기록한다 (부서 판정은 서버가 계산한 활성 부서)
        if (ctx.activeDeptId() != null) {
            updated += jdbc.update(
                "UPDATE approval_line_steps s SET decision_status = 'READ', acted_by_user_id = ?, decided_at_utc = now() " +
                "WHERE s.doc_id = ? AND s.company_code = ? AND s.step_type = 'DEPT_REFERENCE' AND s.target_dept_id = ? " +
                "AND s.decision_status = 'UNREAD' AND EXISTS (SELECT 1 FROM approval_documents d WHERE d.doc_id = s.doc_id AND " + SUBMITTED + ")",
                ctx.userId(), docId, ctx.activeCompanyCode(), ctx.activeDeptId()
            );
        }
        return Map.of("docId", docId, "updated", updated);
    }

    /** 기안 시 합의자·참조자로 고를 수 있는 활성 법인 재직자 */
    @GetMapping("/approvals/participants")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public List<Map<String, Object>> listParticipantCandidates(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        return approvalLineResolver.listCandidates(ctx.activeCompanyCode(), ctx.userId());
    }

    /**
     * 문서 열람 인가자 (목록 가림·PDF·첨부·댓글·이력이 모두 이 함수 하나로 판정한다).
     * = 기안자 + 결재선(결재·합의·참조) 지정자 + 실제 처리한 대결자 + (최종 승인 뒤) 열람자·후결자
     *   + 요청자의 활성 부서가 참조 부서(상신 뒤) 또는 공문 수신 부서(최종 승인 뒤)이면 요청자.
     * 부서 판정은 서버가 ERP 배정으로 계산한 ctx.activeDeptId 와 DB 값으로만 한다 (요청 값 사용 안 함).
     * steps 행에는 step_type, approver_user_id, acted_by_user_id, target_dept_id 가 있어야 한다.
     */
    static Set<String> participants(JdbcTemplate jdbc, AuthContext ctx, Map<String, Object> doc, List<Map<String, Object>> steps) {
        Set<String> users = new HashSet<>();
        users.add(String.valueOf(doc.get("drafter_user_id")));
        String status = String.valueOf(doc.get("status"));
        boolean approved = "APPROVED".equals(status);
        boolean submitted = !"DRAFT".equals(status) && !"DISCARDED".equals(status);
        String myDept = ctx.activeDeptId();
        for (Map<String, Object> step : steps) {
            String type = String.valueOf(step.get("step_type"));
            if (("VIEWER".equals(type) || "POST_APPROVAL".equals(type)) && !approved) continue;
            if ("DEPT_REFERENCE".equals(type)) {
                // 부서 참조 행의 acted_by(첫 열람자)는 권한 근거가 아니다: 지금 그 부서원인지만 본다
                if (submitted && myDept != null && myDept.equals(String.valueOf(step.get("target_dept_id")))) users.add(ctx.userId());
                continue;
            }
            if (step.get("approver_user_id") != null) users.add(String.valueOf(step.get("approver_user_id")));
            if (step.get("acted_by_user_id") != null) users.add(String.valueOf(step.get("acted_by_user_id")));
        }
        if (approved && myDept != null && !users.contains(ctx.userId())) {
            Integer received = jdbc.queryForObject(
                "SELECT COUNT(*) FROM approval_receipts r WHERE r.doc_id = ? AND r.receiver_dept_id = ? AND " + OPEN_RECEIPT,
                Integer.class, ((Number) doc.get("doc_id")).longValue(), myDept);
            if (received != null && received > 0) users.add(ctx.userId());
        }
        return users;
    }

    /** 기안: saveAsDraft=true면 임시 저장(결재선·번호·메일 없음), 아니면 바로 상신 */
    @PostMapping("/approvals/documents")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> draftDocument(AuthContext ctx, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        return saveOrSubmit(ctx, req, null);
    }

    /** 임시 저장 문서 수정(saveAsDraft=true) 또는 상신. 기안자 본인의 DRAFT 문서만 */
    @PutMapping("/approvals/documents/{docId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> updateDraft(AuthContext ctx, @PathVariable Long docId, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        requireOwnDraft(ctx, docId);
        return saveOrSubmit(ctx, req, docId);
    }

    /** 임시 저장 삭제: DISCARDED로 바꾼다 (앱 계정에는 DELETE 권한이 없다) */
    @DeleteMapping("/approvals/documents/{docId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> discardDraft(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        requireOwnDraft(ctx, docId);
        jdbc.update("UPDATE approval_documents SET status = 'DISCARDED' WHERE doc_id = ? AND status = 'DRAFT'", docId);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "DISCARD", "ALLOW");
        return Map.of("docId", docId, "status", "DISCARDED");
    }

    /** 본인 임시 저장 문서인지 확인하고 행을 잠근다: 남의 문서·없는 문서는 404, 상신·삭제된 문서는 409 */
    private void requireOwnDraft(AuthContext ctx, Long docId) {
        List<String> status = jdbc.queryForList(
            "SELECT status FROM approval_documents WHERE doc_id = ? AND company_code = ? AND drafter_user_id = ? FOR UPDATE",
            String.class, docId, ctx.activeCompanyCode(), ctx.userId()
        );
        if (status.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "임시 저장 문서를 찾을 수 없습니다.");
        }
        if (!"DRAFT".equals(status.get(0))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "임시 저장 상태인 문서만 수정·삭제할 수 있습니다.");
        }
    }

    private Map<String, Object> saveOrSubmit(AuthContext ctx, Map<String, Object> req, Long draftId) throws Exception {
        if (!(req.get("formId") instanceof Number formNo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "formId가 필요합니다.");
        }
        Long formId = formNo.longValue();
        List<Map<String, Object>> forms = jdbc.queryForList(
            "SELECT default_steps_json::text AS default_steps_json, schema_json::text AS schema_json, min_security_level, allow_trailing_agreement, current_version_id FROM approval_form_templates " +
            "WHERE form_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            formId, ctx.activeCompanyCode()
        );
        if (forms.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재 법인에서 사용할 수 없는 결재 양식입니다.");
        }
        Map<String, Object> form = forms.get(0);
        String title = String.valueOf(req.get("title"));
        String content = String.valueOf(req.getOrDefault("content", ""));
        boolean urgent = Boolean.TRUE.equals(req.get("urgent"));
        // 문서정보: 공개여부(저장·표시만, 열람 권한엔 아직 반영 안 함)·보존연한(NULL = 양식 기본값). 허용값은 DB CHECK 와 같다
        boolean isPublic = Boolean.TRUE.equals(req.get("isPublic"));
        Integer retentionYears = retentionYears(req.get("retentionYears"));
        boolean saveAsDraft = Boolean.TRUE.equals(req.get("saveAsDraft"));
        // 구조화 양식이면 항목 값을 양식 정의대로 검증·정규화한다 (필수 항목은 상신 때만, 사용일수는 서버 계산)
        String schemaJson = (String) form.get("schema_json");
        List<JsonNode> fieldDefs = ApprovalFormFields.definitions(objectMapper, schemaJson);
        // v2 단계 권한: 기안(DRAFT) 단계에서 editable 이 아닌 항목(예: 총무팀 확인란)은 받지 않고, 필수 검사도 editable 항목만
        JsonNode permissions = objectMapper.readTree(schemaJson).path("permissions");
        Function<String, String> holder = roleHolder(ctx.activeCompanyCode(), ctx.userId(), ctx.activeDeptId());
        ApprovalFormAccess.Stage draftStage = ApprovalFormAccess.Stage.draft(ctx.userId());
        if (req.get("fields") instanceof Map<?, ?> input) {
            for (Object k : input.keySet()) {
                if (!ApprovalFormAccess.EDITABLE.equals(ApprovalFormAccess.access(permissions, String.valueOf(k), draftStage, holder))) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "기안 단계에서 입력할 수 없는 항목입니다: " + k);
                }
            }
        }
        List<JsonNode> draftDefs = fieldDefs.stream()
            .filter(d -> ApprovalFormAccess.EDITABLE.equals(ApprovalFormAccess.access(permissions, d.path("key").asText(), draftStage, holder))).toList();
        Map<String, Object> fields = ApprovalFormFields.validate(draftDefs, req.get("fields"), !saveAsDraft);
        // 사람·부서·조회·첨부 항목은 DB로 다시 확인하고 표시 이름을 서버 값으로 채운다
        lookups.resolveRefs(ctx, draftDefs, fields, draftId);
        Map<String, Object> snapshot = ApprovalFormFields.snapshotExtras(objectMapper, schemaJson);
        Object formVersionId = form.get("current_version_id");
        String opinion = req.get("opinion") instanceof String o ? o.trim() : "";
        if (opinion.length() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기안의견은 1000자를 넘을 수 없습니다.");
        }
        String secLevel = SecurityLevels.requireValid(req.getOrDefault("securityLevel", "INTERNAL"));
        // 양식의 최소 보안등급보다 낮게 기안할 수 없다 (예: 설비투자 품의서를 PUBLIC으로 낮춰 노출하는 것 차단)
        String minSecLevel = String.valueOf(form.get("min_security_level"));
        if (SecurityLevels.rank(secLevel, 0) < SecurityLevels.rank(minSecLevel, 2)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 양식은 보안등급 " + minSecLevel + " 이상으로만 기안할 수 있습니다.");
        }
        // 결재선: 요청에 line(기안자가 편집한 결재선)이 있으면 그대로 검증해 쓰고(2026-12-04 결정: 자유 편집),
        // 없으면 양식 기본 결재선 + 추가 합의(뒤에 붙음)로 서버가 계산한다 (기존 요청 호환).
        // 어느 쪽이든 같은 법인 재직자만, 기안자 본인·중복 불가, 마지막은 결재자. 임시 저장도 같은 검증을 거치고 상신 때 다시 검증한다.
        boolean customLine = req.get("line") != null;
        // 양식이 허용하면(예: 휴가신청서 부서장 결재 → 총무팀 합의) 편집 결재선도 합의로 끝날 수 있다
        boolean allowTrailingAgreement = Boolean.TRUE.equals(form.get("allow_trailing_agreement"));
        ApprovalLineResolver.ResolvedLine resolved = customLine
            ? approvalLineResolver.resolveCustomLine(ctx.activeCompanyCode(), ctx.userId(), req.get("line"),
                req.get("agreementMode"), req.get("referenceUserIds"), req.get("viewerUserIds"), allowTrailingAgreement)
            : approvalLineResolver.resolveWithParticipants(
                ctx.activeCompanyCode(), ctx.userId(), ctx.activeDeptId(), (String) form.get("default_steps_json"),
                req.get("agreementUserIds"), req.get("referenceUserIds"), req.get("viewerUserIds"));
        // 부서 참조·공문 수신처: 같은 법인의 활성 부서만 (서버 검증)
        List<String> deptReferenceIds = approvalLineResolver.parseDeptIds(ctx.activeCompanyCode(), req.get("deptReferenceIds"),
            ApprovalLineResolver.MAX_DEPT_REFERENCES, "참조 부서");
        String docKind = req.get("docKind") == null ? "INTERNAL" : String.valueOf(req.get("docKind")).trim().toUpperCase(Locale.ROOT);
        if (!"INTERNAL".equals(docKind) && !"OUTBOUND".equals(docKind)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "문서 종류는 INTERNAL 또는 OUTBOUND 입니다.");
        }
        List<String> receiverDeptIds = "OUTBOUND".equals(docKind)
            ? approvalLineResolver.parseDeptIds(ctx.activeCompanyCode(), req.get("receiverDeptIds"), MAX_RECEIVER_DEPTS, "수신 부서")
            : List.of();
        if ("OUTBOUND".equals(docKind) && receiverDeptIds.isEmpty() && !saveAsDraft) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "공문은 수신 부서를 한 곳 이상 지정해야 합니다.");
        }

        if (saveAsDraft) {
            Map<String, Object> draftLine = new LinkedHashMap<>();
            if (customLine) {
                List<Map<String, String>> lineOut = new ArrayList<>(resolved.steps().stream()
                    .map(st -> Map.of("type", st.stepType(), "userId", st.approverUserId())).toList());
                resolved.postApprovalUserIds().forEach(u -> lineOut.add(Map.of("type", "POST_APPROVAL", "userId", u)));
                draftLine.put("line", lineOut);
                draftLine.put("agreementMode", ApprovalLineResolver.isParallel(req.get("agreementMode")) ? "PARALLEL" : "SEQUENTIAL");
            } else {
                draftLine.put("agreementUserIds", resolved.steps().stream().filter(st -> "AGREEMENT".equals(st.role()))
                    .map(ApprovalLineResolver.ResolvedStep::approverUserId).toList());
            }
            draftLine.put("referenceUserIds", resolved.referenceUserIds());
            draftLine.put("viewerUserIds", resolved.viewerUserIds());
            draftLine.put("deptReferenceIds", deptReferenceIds);
            draftLine.put("receiverDeptIds", receiverDeptIds);
            Map<String, Object> draftMap = new LinkedHashMap<>(Map.of("content", content, "fields", fields, "fieldDefs", fieldDefs, "draftLine", draftLine));
            draftMap.putAll(snapshot);
            String draftPayload = objectMapper.writeValueAsString(draftMap);
            if (draftId == null) {
                draftId = jdbc.queryForObject(
                    "INSERT INTO approval_documents (doc_no, company_code, dept_id, form_id, drafter_user_id, title, payload_json, security_level, status, is_urgent, doc_kind, form_version_id, is_public, retention_years) " +
                    "VALUES (NULL, ?, ?, ?, ?, ?, ?::jsonb, ?, 'DRAFT', ?, ?, ?, ?, ?) RETURNING doc_id",
                    Long.class, ctx.activeCompanyCode(), ctx.activeDeptId(), formId, ctx.userId(), title, draftPayload, secLevel, urgent, docKind, formVersionId, isPublic, retentionYears
                );
            } else {
                jdbc.update(
                    "UPDATE approval_documents SET dept_id = ?, form_id = ?, title = ?, payload_json = ?::jsonb, security_level = ?, is_urgent = ?, doc_kind = ?, form_version_id = ?, " +
                    "is_public = ?, retention_years = ? WHERE doc_id = ? AND status = 'DRAFT'",
                    ctx.activeDeptId(), formId, title, draftPayload, secLevel, urgent, docKind, formVersionId, isPublic, retentionYears, draftId
                );
            }
            rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(draftId), "SAVE_DRAFT", "ALLOW");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("docId", draftId);
            out.put("docNo", null);
            out.put("status", "DRAFT");
            return out;
        }

        List<ApprovalLineResolver.ResolvedStep> line = resolved.steps();
        Long seq = jdbc.queryForObject("SELECT nextval('approval_doc_no_seq')", Long.class);
        String docNo = ctx.activeCompanyCode() + "-" + java.time.Year.now(java.time.ZoneOffset.UTC) + "-" + String.format("%06d", seq);
        Map<String, Object> payloadMap = new LinkedHashMap<>(Map.of("content", content, "fields", fields, "fieldDefs", fieldDefs, "opinion", opinion));
        payloadMap.putAll(snapshot);
        String payloadJson = objectMapper.writeValueAsString(payloadMap);

        Long docId;
        if (draftId == null) {
            docId = jdbc.queryForObject(
                "INSERT INTO approval_documents (doc_no, company_code, dept_id, form_id, drafter_user_id, title, payload_json, security_level, status, current_step_order, is_urgent, doc_kind, form_version_id, is_public, retention_years) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'IN_PROGRESS', 1, ?, ?, ?, ?, ?) RETURNING doc_id",
                Long.class, docNo, ctx.activeCompanyCode(), ctx.activeDeptId(), formId, ctx.userId(), title, payloadJson, secLevel, urgent, docKind, formVersionId, isPublic, retentionYears
            );
        } else {
            // 기안일은 상신 시점으로 맞춘다
            jdbc.update(
                "UPDATE approval_documents SET doc_no = ?, dept_id = ?, form_id = ?, title = ?, payload_json = ?::jsonb, security_level = ?, " +
                "is_urgent = ?, doc_kind = ?, form_version_id = ?, is_public = ?, retention_years = ?, status = 'IN_PROGRESS', current_step_order = 1, created_at_utc = (NOW() AT TIME ZONE 'UTC') " +
                "WHERE doc_id = ? AND status = 'DRAFT'",
                docNo, ctx.activeDeptId(), formId, title, payloadJson, secLevel, urgent, docKind, formVersionId, isPublic, retentionYears, draftId
            );
            docId = draftId;
        }

        for (ApprovalLineResolver.ResolvedStep step : line) {
            jdbc.update(
                "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, sla_timeout_hours, decision_status) " +
                "VALUES (?, ?, ?, ?, ?, ?, 'PENDING')",
                docId, ctx.activeCompanyCode(), step.stepOrder(), step.approverUserId(), step.stepType(), step.timeoutHours()
            );
        }
        // 1단계 진입: 단계·문서의 상태 진입 시각과 처리 기한
        enterStep(docId, 1);
        // 참조자·열람자는 순서 없는 행: step_order 0, 결재 상태 대신 읽음 여부(UNREAD/READ)를 둔다
        for (String referenceUser : resolved.referenceUserIds()) {
            insertUnorderedStep(docId, ctx.activeCompanyCode(), referenceUser, "REFERENCE");
        }
        for (String viewerUser : resolved.viewerUserIds()) {
            insertUnorderedStep(docId, ctx.activeCompanyCode(), viewerUser, "VIEWER");
        }
        // 후결자: 최종 승인 전까지 WAITING (목록·권한에서 보이지 않음)
        for (String postUser : resolved.postApprovalUserIds()) {
            jdbc.update(
                "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, sla_timeout_hours, decision_status) " +
                "VALUES (?, ?, 0, ?, 'POST_APPROVAL', 24, 'WAITING')",
                docId, ctx.activeCompanyCode(), postUser
            );
        }
        // 부서 참조: 사람 대신 부서를 저장하고, 열람 때 그 부서원인지 판정한다
        for (String deptId : deptReferenceIds) {
            jdbc.update(
                "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, sla_timeout_hours, decision_status, target_dept_id) " +
                "VALUES (?, ?, 0, NULL, 'DEPT_REFERENCE', 0, 'UNREAD', ?)",
                docId, ctx.activeCompanyCode(), deptId
            );
        }
        // 공문 수신처: 최종 승인 전까지 WAITING. 회수 뒤 재상신이면 같은 행을 다시 대기로 돌린다
        for (String deptId : receiverDeptIds) {
            jdbc.update(
                "INSERT INTO approval_receipts (company_code, doc_id, receiver_dept_id, status) VALUES (?, ?, ?, 'WAITING') " +
                "ON CONFLICT (doc_id, receiver_dept_id) DO UPDATE SET status = 'WAITING', assignee_user_id = NULL, received_at_utc = NULL, status_changed_at = now()",
                ctx.activeCompanyCode(), docId, deptId
            );
        }
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) VALUES (?, ?, ?, 'SUBMIT', 0, 'DRAFT', 'IN_PROGRESS', ?)",
            docId, ctx.activeCompanyCode(), ctx.userId(), opinion.isEmpty() ? "신규 기안 상신" : opinion
        );

        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "CREATE", "ALLOW");
        // 대외비 문서는 메일 제목·본문에 내용을 싣지 않는다 (메일은 사내망/정규직 조건 밖으로 전달될 수 있음)
        String mailBody = "신규 결재 문서가 상신되었습니다.\n보안등급: " + secLevel
            + ("CONFIDENTIAL".equals(secLevel) ? "\n내용: [대외비] 그룹웨어에서 확인하세요."
                : "\n" + ApprovalFormFields.summary(fieldDefs.stream()
                    .filter(d -> !ApprovalFormAccess.hiddenSomewhere(permissions, d.path("key").asText())).toList(), fields)
                    + (content.isBlank() ? "" : "\n내용: " + content)
                    + (opinion.isEmpty() ? "" : "\n기안의견: " + opinion));
        // 요청 알림은 1단계(병렬 합의면 그 단계의 모두)에게만, 참조 알림은 참조자에게 (열람자는 최종 승인 때) 발송
        for (ApprovalLineResolver.ResolvedStep first : line) {
            if (first.stepOrder() != 1) break;
            mailer.sendSilently(NotificationMailer.addressOf(first.approverUserId()),
                urgentPrefix(urgent) + requestPrefix(first.stepType()) + " " + docNo + " " + mailTitle(title, secLevel), mailBody);
        }
        for (String referenceUser : resolved.referenceUserIds()) {
            mailer.sendSilently(NotificationMailer.addressOf(referenceUser),
                "[결재 참조] " + docNo + " " + mailTitle(title, secLevel), mailBody);
        }
        return Map.of("docId", docId, "docNo", docNo, "status", "IN_PROGRESS");
    }

    /**
     * 단계 진입: 해당 순서의 대기 중 결재·합의 행에 진입 시각과 기한(sla_timeout_hours, 0이면 없음)을 적고,
     * 문서의 상태 진입 시각·기한을 그 단계로 맞춘다. 문서의 status_changed_at 은 "마지막 전이(상태 또는 단계)" 시각이다.
     */
    private void enterStep(Long docId, int stepOrder) {
        jdbc.update(
            "UPDATE approval_line_steps SET status_changed_at = now(), " +
            "due_at = CASE WHEN sla_timeout_hours > 0 THEN now() + sla_timeout_hours * INTERVAL '1 hour' END " +
            "WHERE doc_id = ? AND step_order = ? AND step_type IN ('APPROVAL','AGREEMENT') AND decision_status = 'PENDING'",
            docId, stepOrder);
        jdbc.update(
            "UPDATE approval_documents SET status_changed_at = now(), due_at = (SELECT MIN(s.due_at) FROM approval_line_steps s " +
            "WHERE s.doc_id = ? AND s.step_order = ? AND s.step_type IN ('APPROVAL','AGREEMENT') AND s.decision_status = 'PENDING') WHERE doc_id = ?",
            docId, stepOrder, docId);
    }

    private void insertUnorderedStep(Long docId, String company, String userId, String stepType) {
        jdbc.update(
            "INSERT INTO approval_line_steps (doc_id, company_code, step_order, approver_user_id, step_type, sla_timeout_hours, decision_status) " +
            "VALUES (?, ?, 0, ?, ?, 0, 'UNREAD')",
            docId, company, userId, stepType
        );
    }

    /** 문서별 보존연한 허용값 (년, 0 = 영구). DB CHECK chk_approval_doc_retention 과 같다 */
    static final Set<Integer> RETENTION_YEARS = Set.of(0, 1, 3, 5, 10, 30);

    /** 보존연한 입력: 없거나 null 이면 양식 기본값(NULL), 허용 목록 밖이면 400 */
    static Integer retentionYears(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Integer n && RETENTION_YEARS.contains(n)) return n;
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보존연한은 1·3·5·10·30년 또는 영구(0)만 고를 수 있습니다.");
    }

    private static String urgentPrefix(boolean urgent) {
        return urgent ? "[긴급] " : "";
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

        // 합의 단계의 반대(REJECT)도 문서를 반려로 끝낸다 (DISAGREED 단계 기록)
        // 1) 활성 법인 문서만, 동시 처리 방지를 위해 행 잠금
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT d.doc_no, d.title, d.drafter_user_id, d.company_code, d.dept_id, d.status, d.current_step_order, d.security_level, d.is_urgent, f.workflow_type, " +
            "d.payload_json::text AS payload_json " +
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

        // 2) 최종 승인된 문서는 후결만 처리한다 (문서 결과는 바뀌지 않음)
        if ("APPROVED".equals(prevStatus)) {
            return decidePostApproval(ctx, docId, doc, action, comment);
        }
        // 진행 중 문서만 처리 (완료/반려 문서 재처리 차단)
        if (!"IN_PROGRESS".equals(prevStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리가 완료된 결재 문서입니다.");
        }

        // 참조·열람·부서 참조·후결 행은 결재 순서에 들어가지 않는다.
        // 병렬 합의 단계는 같은 단계 번호에 여러 줄이 있다: 처리자의 줄(지정자 본인 우선, 없으면 대결로 맡은 줄)만 처리한다.
        List<Map<String, Object>> pending = jdbc.queryForList(
            "SELECT step_id, approver_user_id, step_type FROM approval_line_steps " +
            "WHERE doc_id = ? AND step_order = ? AND step_type IN ('APPROVAL','AGREEMENT') AND decision_status = 'PENDING' " +
            "ORDER BY step_id FOR UPDATE",
            docId, currentOrder
        );
        if (pending.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "현재 결재 단계가 유효하지 않습니다.");
        }
        Map<String, Object> myStep = pending.stream()
            .filter(s -> ctx.userId().equals(String.valueOf(s.get("approver_user_id")))).findFirst()
            .orElseGet(() -> pending.stream()
                .filter(s -> hasValidAgency(docCompany, String.valueOf(s.get("approver_user_id")), ctx.userId(), securityLevel))
                .findFirst().orElse(pending.get(0)));
        long myStepId = ((Number) myStep.get("step_id")).longValue();
        String approver = String.valueOf(myStep.get("approver_user_id"));
        boolean isAgreement = "AGREEMENT".equals(String.valueOf(myStep.get("step_type")));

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
        // 합의 단계는 합의(APPROVE)·반대(REJECT)·대결만 가능하고 전결로 문서를 끝낼 수 없다
        if ("ARBITRARY".equals(action) && isAgreement) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "합의 단계에서는 전결할 수 없습니다.");
        }
        if ("ARBITRARY".equals(action) && (!isDesignated || "CRITICAL".equals(String.valueOf(doc.get("workflow_type"))))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 문서는 전결 처리할 수 없습니다.");
        }
        // 남은 합의가 있으면 전결 불가 (전결로 합의 절차를 건너뛰는 것 차단)
        if ("ARBITRARY".equals(action)) {
            Integer pendingAgreements = jdbc.queryForObject(
                "SELECT COUNT(*) FROM approval_line_steps WHERE doc_id = ? AND step_type = 'AGREEMENT' " +
                "AND step_order >= ? AND step_id <> ? AND decision_status = 'PENDING'",
                Integer.class, docId, currentOrder, myStepId
            );
            if (pendingAgreements != null && pendingAgreements > 0) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "합의가 남아 있어 전결할 수 없습니다.");
            }
        }

        // 반려·반대는 사유가 있어야 한다 (결재선에 이름 아래 표시, 기안자 알림 메일에 포함)
        if ("REJECT".equals(action) && comment.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, isAgreement ? "반대 사유를 입력하세요." : "반려 사유를 입력하세요.");
        }
        // 결재 단계 항목 입력 (v2 양식의 단계 권한 editable 항목만, 스냅샷 기준)
        if (req.get("fields") != null) {
            applyStepFields(ctx, docId, doc, approver, String.valueOf(myStep.get("step_type")), currentOrder, req.get("fields"));
        }
        String stepStatus = switch (action) {
            case "REJECT" -> isAgreement ? "DISAGREED" : "REJECTED";
            case "ARBITRARY" -> "ARBITRARY_APPROVED";
            default -> isAgent ? "DELEGATED" : (isAgreement ? "AGREED" : "APPROVED");
        };
        jdbc.update(
            "UPDATE approval_line_steps SET decision_status = ?, acted_by_user_id = ?, comment = ?, decided_at_utc = (NOW() AT TIME ZONE 'UTC') " +
            "WHERE step_id = ? AND decision_status = 'PENDING'",
            stepStatus, isAgent ? ctx.userId() : null, comment, myStepId
        );

        // 다음 상태: 반려·전결은 즉시 종료, 같은 단계에 남은 병렬 합의가 있으면 그대로, 아니면 다음 단계(없으면 완료)
        String nextStatus = prevStatus;
        int nextOrder = currentOrder;
        boolean stageDone = pending.size() == 1;
        if ("REJECT".equals(action)) {
            nextStatus = "REJECTED";
        } else if ("ARBITRARY".equals(action)) {
            nextStatus = "APPROVED";
            // 전결: 뒤에 남은 결재 단계는 처리할 필요가 없으므로 SKIPPED 로 닫는다 (남은 합의가 있으면 위에서 이미 거부)
            jdbc.update(
                "UPDATE approval_line_steps SET decision_status = 'SKIPPED', decided_at_utc = now() " +
                "WHERE doc_id = ? AND step_type IN ('APPROVAL','AGREEMENT') AND decision_status = 'PENDING' AND step_id <> ?",
                docId, myStepId);
        } else if (stageDone) {
            Integer following = jdbc.queryForObject(
                "SELECT MIN(step_order) FROM approval_line_steps WHERE doc_id = ? AND step_order > ? AND step_type IN ('APPROVAL','AGREEMENT')",
                Integer.class, docId, currentOrder);
            if (following == null) {
                nextStatus = "APPROVED";
            } else {
                nextOrder = following;
            }
        }

        jdbc.update(
            "UPDATE approval_documents SET status = ?, current_step_order = ?, completed_at_utc = CASE WHEN ? IN ('APPROVED','REJECTED') THEN (NOW() AT TIME ZONE 'UTC') ELSE NULL END " +
            "WHERE doc_id = ? AND status = 'IN_PROGRESS'",
            nextStatus, nextOrder, nextStatus, docId
        );
        if (!nextStatus.equals(prevStatus)) {
            // 종결: 기한 없음, 상태 진입 시각 갱신
            jdbc.update("UPDATE approval_documents SET status_changed_at = now(), due_at = NULL WHERE doc_id = ?", docId);
        } else if (nextOrder != currentOrder) {
            enterStep(docId, nextOrder);
        }
        if ("APPROVED".equals(nextStatus)) {
            // 최종 승인: 후결 단계를 열고, 공문이면 수신 부서에 배부한다
            jdbc.update(
                "UPDATE approval_line_steps SET decision_status = 'PENDING', status_changed_at = now(), " +
                "due_at = CASE WHEN sla_timeout_hours > 0 THEN now() + sla_timeout_hours * INTERVAL '1 hour' END " +
                "WHERE doc_id = ? AND step_type = 'POST_APPROVAL' AND decision_status = 'WAITING'", docId);
            jdbc.update(
                "UPDATE approval_receipts SET status = 'RECEIVED', received_at_utc = now(), status_changed_at = now() " +
                "WHERE doc_id = ? AND status = 'WAITING'", docId);
        }
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            docId, docCompany, ctx.userId(), action, currentOrder, prevStatus, nextStatus, comment
        );

        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), action, "ALLOW");
        // 병렬 합의 단계가 아직 진행 중이면(다른 합의자 대기) 알림을 보내지 않는다
        if (!nextStatus.equals(prevStatus) || nextOrder != currentOrder) {
            notifyDecision(doc, docId, nextStatus, nextOrder, stepStatus, comment, ctx.userId());
        }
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
            if ("APPROVED".equals(nextStatus)) {
                // 열람자는 최종 승인된 문서만 받는다 (의견은 싣지 않는다)
                jdbc.queryForList("SELECT approver_user_id FROM approval_line_steps WHERE doc_id = ? AND step_type = 'VIEWER'",
                        String.class, docId)
                    .forEach(viewer -> mailer.sendSilently(NotificationMailer.addressOf(viewer), "[결재 열람] " + docNo + " " + title,
                        "결재가 완료된 문서의 열람자로 지정되었습니다.\n보안등급: " + securityLevel));
                jdbc.queryForList("SELECT approver_user_id FROM approval_line_steps WHERE doc_id = ? AND step_type = 'POST_APPROVAL' AND decision_status = 'PENDING'",
                        String.class, docId)
                    .forEach(post -> mailer.sendSilently(NotificationMailer.addressOf(post), "[후결 요청] " + docNo + " " + title,
                        "결재가 완료된 문서의 후결 차례입니다.\n보안등급: " + securityLevel));
                // 공문 수신 알림: 수신 부서의 부서장에게 (수신자는 DB 수신처·ERP 배정으로만 정한다)
                jdbc.queryForList(
                        "SELECT DISTINCT a.user_id FROM approval_receipts r JOIN user_dept_assignments a ON a.dept_id = r.receiver_dept_id " +
                        "AND a.company_code = r.company_code AND a.position_role = 'DEPT_HEAD' " +
                        "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
                        "WHERE r.doc_id = ? AND r.status = 'RECEIVED'", String.class, docId)
                    .forEach(head -> mailer.sendSilently(NotificationMailer.addressOf(head), "[공문 수신] " + docNo + " " + title,
                        "부서로 공문이 수신되었습니다. 결재 수신함에서 접수하세요.\n보안등급: " + securityLevel));
            }
            return;
        }
        List<Map<String, Object>> next = jdbc.queryForList(
            "SELECT approver_user_id, step_type FROM approval_line_steps " +
            "WHERE doc_id = ? AND step_order = ? AND step_type IN ('APPROVAL','AGREEMENT') AND decision_status = 'PENDING'",
            docId, nextOrder
        );
        // 다음 단계가 병렬 합의면 그 단계의 모두에게 보낸다
        for (Map<String, Object> step : next) {
            String nextUser = String.valueOf(step.get("approver_user_id"));
            if (nextUser.equals(actorUserId)) continue;
            mailer.sendSilently(NotificationMailer.addressOf(nextUser),
                urgentPrefix(Boolean.TRUE.equals(doc.get("is_urgent"))) + requestPrefix(String.valueOf(step.get("step_type"))) + " " + docNo + " " + title,
                "결재 차례가 되었습니다.\n이전 단계: " + stepStatus + " (" + actorUserId + ")\n보안등급: " + securityLevel + commentLine);
        }
    }

    /**
     * 후결: 최종 승인된 문서의 후결 단계를 확인 처리한다. 문서 상태(APPROVED)는 바뀌지 않는다.
     * - 지정 후결자 본인 또는 유효 대결자만, 확인(APPROVE/DELEGATE)만 가능 (반려·전결은 결과를 바꾸므로 불가)
     */
    private Map<String, Object> decidePostApproval(AuthContext ctx, Long docId, Map<String, Object> doc, String action, String comment) {
        String docCompany = String.valueOf(doc.get("company_code"));
        String securityLevel = String.valueOf(doc.get("security_level"));
        List<Map<String, Object>> pending = jdbc.queryForList(
            "SELECT step_id, approver_user_id FROM approval_line_steps WHERE doc_id = ? AND step_type = 'POST_APPROVAL' " +
            "AND decision_status = 'PENDING' ORDER BY step_id FOR UPDATE", docId);
        Map<String, Object> myStep = pending.stream().filter(s -> ctx.userId().equals(String.valueOf(s.get("approver_user_id")))).findFirst()
            .orElseGet(() -> pending.stream()
                .filter(s -> hasValidAgency(docCompany, String.valueOf(s.get("approver_user_id")), ctx.userId(), securityLevel))
                .findFirst().orElse(null));
        if (myStep == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리가 완료된 결재 문서입니다.");
        }
        String approver = String.valueOf(myStep.get("approver_user_id"));
        boolean isAgent = !approver.equals(ctx.userId());
        List<String> actors = isAgent ? List.of(approver, ctx.userId()) : List.of(approver);
        authorizer.require(ctx, "APPROVAL_DOC", "APPROVE", Map.of(
            "company_code", docCompany,
            "security_level", securityLevel,
            "approver_ids", actors,
            "authorized_user_ids", actors,
            "resource_id", String.valueOf(docId)
        ));
        if (!"APPROVE".equals(action) && !"DELEGATE".equals(action)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "후결은 확인만 할 수 있습니다 (반려·전결 불가).");
        }
        jdbc.update(
            "UPDATE approval_line_steps SET decision_status = 'POST_APPROVED', acted_by_user_id = ?, comment = ?, decided_at_utc = now() " +
            "WHERE step_id = ? AND decision_status = 'PENDING'",
            isAgent ? ctx.userId() : null, comment, ((Number) myStep.get("step_id")).longValue());
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) " +
            "VALUES (?, ?, ?, 'POST_APPROVE', 0, 'APPROVED', 'APPROVED', ?)",
            docId, docCompany, ctx.userId(), comment);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "POST_APPROVE", "ALLOW");
        return Map.of("docId", docId, "status", "APPROVED", "stepStatus", "POST_APPROVED");
    }

    /** 다음 처리자에게 보내는 메일 머리말: 합의 단계면 [합의 요청], 결재 단계면 [결재 요청] */
    private static String requestPrefix(String stepType) {
        return "AGREEMENT".equals(stepType) ? "[합의 요청]" : "[결재 요청]";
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

    /**
     * 결재 문서(PDF·첨부) 다운로드 판정. doc 에는 company_code, dept_id, security_level, status, drafter_user_id 가 있어야 한다.
     * - 인가자 = 기안자 + 결재선 지정자 + 실제 처리한 대결자 + (최종 승인 뒤) 열람자. 요청자 본인을 임의로 넣지 않는다.
     * - 정책 엔진은 대외비에서만 인가자를 확인하므로, 등급과 무관하게 인가자(또는 시스템 관리자)만 허용한다.
     */
    static AuthzDecision downloadDecision(JdbcTemplate jdbc, ResourceAuthorizer authorizer, AuthContext ctx,
                                          Map<String, Object> doc, long docId) {
        Map<String, Object> withId = new HashMap<>(doc);
        withId.put("doc_id", docId);
        Set<String> authorizedUsers = participants(jdbc, ctx, withId,
            jdbc.queryForList("SELECT approver_user_id, acted_by_user_id, step_type, target_dept_id FROM approval_line_steps WHERE doc_id = ?", docId));
        if (isDeptReader(ctx, doc)) authorizedUsers.add(ctx.userId());
        AuthzDecision decision = authorizer.evaluate(ctx, "APPROVAL_DOC", "DOWNLOAD", Map.of(
            "company_code", doc.get("company_code"),
            "security_level", String.valueOf(doc.get("security_level")),
            "authorized_user_ids", authorizedUsers,
            "resource_id", String.valueOf(docId)
        ));
        if (decision.allowed() && !authorizedUsers.contains(ctx.userId()) && !ctx.hasAnyRole(List.of("SYSTEM_ADMIN"))) {
            return AuthzDecision.deny("APPROVAL_PARTICIPANT_REQUIRED", "결재 문서의 기안자·결재선·참조·열람자만 내려받을 수 있습니다.");
        }
        return decision;
    }

    // ── PDF 출력 ─────────────────────────────────────────────

    /** 모든 페이지에 반투명 대각선 워터마크를 그린다 (ASCII 문구만: 기본 폰트에 한글이 없다 — 한글 폰트는 S02) */
    private static final class Watermark extends com.lowagie.text.pdf.PdfPageEventHelper {
        private final String text;

        Watermark(String text) {
            this.text = text;
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            try {
                com.lowagie.text.pdf.PdfContentByte cb = writer.getDirectContent();
                com.lowagie.text.pdf.PdfGState gs = new com.lowagie.text.pdf.PdfGState();
                gs.setFillOpacity(0.15f);
                cb.saveState();
                cb.setGState(gs);
                cb.beginText();
                cb.setFontAndSize(com.lowagie.text.pdf.BaseFont.createFont(), 16);
                com.lowagie.text.Rectangle page = document.getPageSize();
                cb.showTextAligned(com.lowagie.text.Element.ALIGN_CENTER, text, page.getWidth() / 2, page.getHeight() / 2, 45);
                cb.endText();
                cb.restoreState();
            } catch (Exception e) {
                // 워터마크 없이 내보내지 않는다
                throw new IllegalStateException("워터마크 생성 실패", e);
            }
        }
    }

    // ── 양식 단계 권한 (S02) ──────────────────────────────────

    /** 이 문서에서 역할을 맡는 사람 (필드 권한 role 판정용). 문서의 법인·기안자·기안 부서 기준, 요청 값은 쓰지 않는다 */
    private Function<String, String> roleHolder(String company, String drafter, String deptId) {
        Map<String, String> cache = new HashMap<>();
        return role -> cache.computeIfAbsent(role, r -> approvalLineResolver.approverForRole(company, drafter, deptId, r).orElse(""));
    }

    /**
     * v2 문서 payload 에서 요청자의 단계에 숨김인 항목을 뺀 JSON (값과 정의 모두). 단계 권한이 없는 문서는 원문 그대로.
     * editableOut 이 있으면 지금 요청자가 결재할 차례인 단계(지정자 또는 유효 대결자)에서 고칠 수 있는 항목을 담는다.
     */
    private String visiblePayload(AuthContext ctx, Map<String, Object> doc, List<Map<String, Object>> steps, List<String> editableOut) {
        String raw = String.valueOf(doc.get("payload_json"));
        JsonNode root;
        try {
            root = objectMapper.readTree(raw);
        } catch (Exception e) {
            return raw;
        }
        JsonNode permissions = root.path("formPermissions");
        if (!(root instanceof ObjectNode payload) || !permissions.isArray() || permissions.isEmpty()) return raw;
        String company = String.valueOf(doc.get("company_code"));
        String security = String.valueOf(doc.get("security_level"));
        Function<String, String> holder = roleHolder(company, String.valueOf(doc.get("drafter_user_id")), String.valueOf(doc.get("dept_id")));
        String me = ctx.userId();
        List<ApprovalFormAccess.Stage> stages = new ArrayList<>();
        ApprovalFormAccess.Stage acting = null;
        if (me.equals(String.valueOf(doc.get("drafter_user_id")))) stages.add(ApprovalFormAccess.Stage.draft(me));
        for (Map<String, Object> s : steps) {
            String type = String.valueOf(s.get("step_type"));
            String approver = s.get("approver_user_id") == null ? null : String.valueOf(s.get("approver_user_id"));
            int order = ((Number) s.get("step_order")).intValue();
            boolean line = "APPROVAL".equals(type) || "AGREEMENT".equals(type);
            boolean pending = line && "PENDING".equals(String.valueOf(s.get("decision_status")));
            boolean mine = me.equals(approver) || me.equals(String.valueOf(s.get("acted_by_user_id")))
                || ("DEPT_REFERENCE".equals(type) && ctx.activeDeptId() != null && ctx.activeDeptId().equals(String.valueOf(s.get("target_dept_id"))))
                || (pending && approver != null && hasValidAgency(company, approver, me, security));
            if (!mine) continue;
            ApprovalFormAccess.Stage stage = ApprovalFormAccess.Stage.ofStep(type, order, approver);
            stages.add(stage);
            if (pending && "IN_PROGRESS".equals(String.valueOf(doc.get("status"))) && doc.get("current_step_order") instanceof Number cur && cur.intValue() == order) {
                acting = stage;
            }
        }
        ArrayNode kept = objectMapper.createArrayNode();
        for (JsonNode d : payload.path("fieldDefs")) {
            String key = d.path("key").asText();
            if (ApprovalFormAccess.HIDDEN.equals(ApprovalFormAccess.viewAccess(permissions, key, stages, holder))) {
                if (payload.path("fields") instanceof ObjectNode values) values.remove(key);
                continue;
            }
            kept.add(d);
            if (editableOut != null && acting != null
                && ApprovalFormAccess.EDITABLE.equals(ApprovalFormAccess.access(permissions, key, acting, holder))) {
                editableOut.add(key);
            }
        }
        payload.set("fieldDefs", kept);
        return payload.toString();
    }

    /**
     * 결재 처리와 함께 받은 항목 값 (v2 양식). 처리하는 단계에서 editable 인 항목만, 문서 스냅샷 정의로 검증한다.
     * 단계 권한이 없는 문서(v1)는 결재 단계 기본값이 readonly 라 어떤 항목도 바꿀 수 없다.
     */
    private void applyStepFields(AuthContext ctx, Long docId, Map<String, Object> doc, String approver, String stepType, int order, Object raw) {
        if (!(raw instanceof Map<?, ?> input)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "항목 값 형식이 올바르지 않습니다.");
        if (input.isEmpty()) return;
        ObjectNode payload;
        try {
            payload = (ObjectNode) objectMapper.readTree(String.valueOf(doc.get("payload_json")));
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "문서 내용을 읽을 수 없습니다.");
        }
        List<JsonNode> defs = new ArrayList<>();
        payload.path("fieldDefs").forEach(defs::add);
        Map<String, Object> normalized = ApprovalFormFields.validate(defs, input, false);
        Function<String, String> holder = roleHolder(String.valueOf(doc.get("company_code")), String.valueOf(doc.get("drafter_user_id")), String.valueOf(doc.get("dept_id")));
        ApprovalFormAccess.Stage stage = ApprovalFormAccess.Stage.ofStep(stepType, order, approver);
        for (Object k : input.keySet()) {
            if (!ApprovalFormAccess.EDITABLE.equals(ApprovalFormAccess.access(payload.path("formPermissions"), String.valueOf(k), stage, holder))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 결재 단계에서 고칠 수 없는 항목입니다: " + k);
            }
        }
        lookups.resolveRefs(ctx, defs, normalized, docId);
        ObjectNode values = payload.path("fields") instanceof ObjectNode f ? f : payload.putObject("fields");
        for (Object k : input.keySet()) {
            String key = String.valueOf(k);
            if (normalized.containsKey(key)) values.set(key, objectMapper.valueToTree(normalized.get(key)));
            else values.remove(key);
        }
        jdbc.update("UPDATE approval_documents SET payload_json = ?::jsonb WHERE doc_id = ?", payload.toString(), docId);
    }

    @GetMapping("/approvals/documents/{docId}/pdf")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "DOWNLOAD")
    public ResponseEntity<byte[]> exportApprovalPdf(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT d.doc_id, d.doc_no, d.company_code, d.dept_id, d.title, d.security_level, d.status, d.drafter_user_id, d.payload_json::text AS payload_json, d.created_at_utc, " +
            "f.form_name, u.full_name AS drafter_name, dd.dept_name " +
            "FROM approval_documents d JOIN approval_form_templates f ON d.form_id = f.form_id " +
            "LEFT JOIN erp_users u ON u.user_id = d.drafter_user_id LEFT JOIN erp_departments dd ON dd.dept_id = d.dept_id " +
            "WHERE d.doc_id = ? AND d.company_code = ?",
            docId, ctx.activeCompanyCode()
        );
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        Map<String, Object> doc = docs.get(0);

        AuthzDecision decision = downloadDecision(jdbc, authorizer, ctx, doc, docId);
        if (!decision.allowed()) {
            // 거부 기록은 예외 롤백과 무관하게 남도록 별도 트랜잭션으로 저장
            rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "DOWNLOAD", "DENY");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }

        // 다운로드 허용 기록 (읽기 전용 트랜잭션이므로 별도 쓰기 트랜잭션으로 저장)
        rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "DOWNLOAD", "ALLOW");

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            List<Map<String, Object>> pdfSteps = jdbc.queryForList(
                "SELECT s.step_order, s.approver_user_id, s.acted_by_user_id, s.step_type, s.decision_status, s.target_dept_id, u.full_name AS approver_name " +
                "FROM approval_line_steps s LEFT JOIN erp_users u ON u.user_id = s.approver_user_id WHERE s.doc_id = ? ORDER BY s.step_order", docId);
            // 요청자 단계에서 숨김인 항목은 빼고 그린다 (화면과 같은 판정)
            com.fasterxml.jackson.databind.JsonNode payload = objectMapper.readTree(visiblePayload(ctx, doc, pdfSteps, null));
            List<Map<String, Object>> box = pdfSteps.stream()
                .filter(s -> "APPROVAL".equals(s.get("step_type")) || "AGREEMENT".equals(s.get("step_type"))).toList();
            Document pdf = new Document(ApprovalPdfLayout.pageSize(payload), 36, 36, 36, 36);
            PdfWriter writer = PdfWriter.getInstance(pdf, baos);
            // 유출 추적 워터마크: 내려받은 사람(서버가 아는 사용자 ID)·법인·UTC 시각·보안등급. 요청 값은 쓰지 않는다
            writer.setPageEvent(new Watermark("USER " + ctx.userId() + " / " + ctx.activeCompanyCode() + " / "
                + Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + " / " + doc.get("security_level")));
            pdf.open();
            pdf.add(new Paragraph("[SECURITY: " + doc.get("security_level") + " | USER: " + ctx.userId() + " | UTC: " + Instant.now() + "]"));
            ApprovalPdfLayout.write(pdf, doc, payload, box, objectMapper);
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
