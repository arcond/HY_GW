package com.groupware.runtime.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [S04] 결재양식 관리 목록·복제.
 * - 목록은 사용 중지 양식까지 준다 (기안용 GET /approvals/forms 는 사용 양식만이라 관리 화면에서 다시 켤 수 없었다).
 * - 보안 의도: RLS 로 현재 법인과 전사(ALL) 양식만 보인다. 복제 대상 법인은 현재 법인 또는 ALL(SYSTEM_ADMIN)만이며,
 *   권한은 대상 법인으로 다시 판정한다. 다른 법인으로 바로 복제하는 것은 RLS 를 우회해야 해서 받지 않는다 (Step 1 결정 4).
 */
@RestController
@RequestMapping("/bff/v1/admin/approval-forms")
public class ApprovalFormAdminController {

    private static final java.util.regex.Pattern FORM_CODE = java.util.regex.Pattern.compile("^[A-Z][A-Z0-9_]{1,49}$");
    private static final java.util.regex.Pattern CATEGORY_CODE = java.util.regex.Pattern.compile("^[A-Z0-9_]{1,50}$");

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver approvalLineResolver;

    public ApprovalFormAdminController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer,
                                       ObjectMapper objectMapper, ApprovalLineResolver approvalLineResolver) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.objectMapper = objectMapper;
        this.approvalLineResolver = approvalLineResolver;
    }

    /** 양식 관리 목록: category(분류 코드)·company(ALL 또는 현재 법인)·status(ACTIVE/INACTIVE) 거르기 */
    @GetMapping
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> list(AuthContext ctx,
                                         @RequestParam(required = false) String category,
                                         @RequestParam(required = false) String company,
                                         @RequestParam(required = false) String status) {
        rlsAudit.applyRls(ctx);
        String active = ctx.activeCompanyCode();
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", active));
        StringBuilder where = new StringBuilder("f.company_code IN ('ALL', ?)");
        List<Object> args = new ArrayList<>(List.of(active));
        if (company != null && !company.isBlank()) {
            String c = company.trim().toUpperCase(Locale.ROOT);
            if (!"ALL".equals(c) && !active.equals(c)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "법인 필터는 ALL 또는 현재 법인만 쓸 수 있습니다.");
            }
            where.append(" AND f.company_code = ?");
            args.add(c);
        }
        if (category != null && !category.isBlank()) {
            String c = category.trim().toUpperCase(Locale.ROOT);
            if (!CATEGORY_CODE.matcher(c).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "분류 코드가 올바르지 않습니다.");
            where.append(" AND c.category_code = ?");
            args.add(c);
        }
        if (status != null && !status.isBlank()) {
            String s = status.trim().toUpperCase(Locale.ROOT);
            if (!"ACTIVE".equals(s) && !"INACTIVE".equals(s)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "상태는 ACTIVE 또는 INACTIVE 입니다.");
            where.append(" AND f.active_yn = ?");
            args.add("ACTIVE".equals(s));
        }
        // 사용 문서 수는 RLS 때문에 현재 법인 문서만 센다 (버린 임시 저장 제외)
        return jdbc.queryForList(
            "SELECT f.form_id, f.company_code, f.form_code, f.form_name, f.workflow_type, f.min_security_level, f.active_yn AS active, " +
            "f.allow_trailing_agreement, f.default_steps_json::text AS default_steps_json, f.schema_json::text AS schema_json, f.current_version_id, " +
            "c.category_code, c.category_name, c.sort_order AS category_sort, " +
            "cv.version_no AS current_version_no, " +
            "CASE WHEN cv.version_id IS NULL THEN NULL ELSE COALESCE((cv.schema_json->>'schemaVersion')::int, 1) END AS schema_version, " +
            "dv.version_id AS draft_version_id, dv.version_no AS draft_version_no, " +
            "f.updated_by, f.updated_at_utc, " +
            "(SELECT COUNT(*) FROM approval_documents d WHERE d.form_id = f.form_id AND d.status <> 'DISCARDED') AS doc_count " +
            "FROM approval_form_templates f JOIN approval_form_categories c ON c.category_id = f.category_id " +
            "LEFT JOIN approval_form_versions cv ON cv.version_id = f.current_version_id " +
            "LEFT JOIN LATERAL (SELECT v.version_id, v.version_no FROM approval_form_versions v WHERE v.form_id = f.form_id AND v.status = 'DRAFT' " +
            "  ORDER BY v.version_no DESC LIMIT 1) dv ON TRUE " +
            "WHERE " + where + " ORDER BY c.sort_order, f.form_name, f.form_id",
            args.toArray());
    }

    /**
     * 복제: 원본의 현재 게시 정의·설정으로 새 양식을 사용 중지 상태로 만든다 (v1 게시). 관리자가 확인한 뒤 켠다.
     * 원본은 현재 법인 또는 ALL 양식, 대상은 현재 법인 또는 ALL(SYSTEM_ADMIN).
     */
    @PostMapping("/{formId}/clone")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> cloneForm(AuthContext ctx, @PathVariable Long formId, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String active = ctx.activeCompanyCode();
        List<Map<String, Object>> src = jdbc.queryForList(
            "SELECT f.company_code, f.workflow_type, f.min_security_level, f.allow_trailing_agreement, f.default_steps_json::text AS default_steps_json, " +
            "f.schema_json::text AS schema_json, f.current_version_id, c.category_code " +
            "FROM approval_form_templates f JOIN approval_form_categories c ON c.category_id = f.category_id " +
            "WHERE f.form_id = ? AND f.company_code IN ('ALL', ?)", formId, active);
        if (src.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 양식을 찾을 수 없습니다.");
        Map<String, Object> s = src.get(0);
        if (s.get("current_version_id") == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "게시된 버전이 없는 양식은 복제할 수 없습니다.");

        String target = String.valueOf(req.getOrDefault("targetCompany", active)).trim().toUpperCase(Locale.ROOT);
        if (!"ALL".equals(target) && !active.equals(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "다른 법인으로는 바로 복제할 수 없습니다. 그 법인으로 전환한 뒤 전사(ALL) 양식에서 복제하세요.");
        }
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", target));
        String formCode = String.valueOf(req.getOrDefault("formCode", "")).trim().toUpperCase(Locale.ROOT);
        if (!FORM_CODE.matcher(formCode).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "양식 코드는 영문 대문자로 시작하는 영문·숫자·_ 2~50자입니다.");
        }
        String formName = req.get("formName") instanceof String n ? n.trim() : "";
        if (formName.isEmpty() || formName.length() > 150) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "양식 이름은 1~150자입니다.");
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM approval_form_templates WHERE company_code = ? AND form_code = ?", Integer.class, target, formCode);
        if (dup != null && dup > 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 법인에 같은 양식 코드가 있습니다: " + formCode);

        // 분류는 대상 법인에서 보이는 같은 코드, 없으면 기본 분류(1)
        List<Long> cat = jdbc.queryForList(
            "SELECT category_id FROM approval_form_categories WHERE category_code = ? AND active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "ORDER BY (company_code = ?) DESC LIMIT 1", Long.class, s.get("category_code"), target, target);
        Long categoryId = cat.isEmpty() ? Long.valueOf(1) : cat.get(0);

        // 기본 결재선: 전사(ALL) 대상이면 특정인 단계를 뺀다 (법인마다 사람이 다름). 결재 단계가 없어지면 기본값(부서장)
        List<Map<String, Object>> steps = new ArrayList<>();
        List<?> srcSteps = s.get("default_steps_json") == null ? List.of() : objectMapper.readValue(String.valueOf(s.get("default_steps_json")), List.class);
        for (Object o : srcSteps == null ? List.of() : srcSteps) {
            if (o instanceof Map<?, ?> m && !("ALL".equals(target) && m.get("userId") != null)) {
                Map<String, Object> copy = new LinkedHashMap<>();
                m.forEach((k, v) -> copy.put(String.valueOf(k), v));
                steps.add(copy);
            }
        }
        boolean hasApproval = steps.stream().anyMatch(m -> !"AGREEMENT".equals(String.valueOf(m.get("type")).toUpperCase(Locale.ROOT)));
        String stepsJson = objectMapper.writeValueAsString(approvalLineResolver.normalizeTemplateSteps(target, hasApproval ? steps : null));

        String schemaJson = String.valueOf(s.get("schema_json"));
        Long newId = jdbc.queryForObject(
            "INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, " +
            "min_security_level, created_by, allow_trailing_agreement, active_yn, updated_by, updated_at_utc) " +
            "VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, FALSE, ?, now()) RETURNING form_id",
            Long.class, categoryId, target, formCode, formName, s.get("workflow_type"), schemaJson, stepsJson,
            s.get("min_security_level"), ctx.userId(), Boolean.TRUE.equals(s.get("allow_trailing_agreement")), ctx.userId());
        ApprovalFormVersionController.publishSchema(jdbc, newId, schemaJson, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", String.valueOf(newId), "ADMIN_MANAGE", "ALLOW");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("formId", newId);
        out.put("companyCode", target);
        out.put("formCode", formCode);
        out.put("formName", formName);
        out.put("active", false);
        return out;
    }
}
