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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [전자결재] 양식 정의 버전 관리 (S02): 목록·DRAFT 생성/수정·게시·폐기.
 * - 보안 의도: 권한은 DB 에서 읽은 양식의 법인으로 판정한다 (ALL 양식은 SYSTEM_ADMIN 만, RLS WITH CHECK 도 같은 조건).
 * - 게시된 버전은 바꿀 수 없다 (여기서 409, DB 트리거가 한 번 더 막는다).
 * - 게시하면 새 기안부터 그 버전을 쓴다. 이미 상신된 문서는 저장 시점 스냅샷(fieldDefs·formPermissions)을 계속 쓴다.
 */
@RestController
@RequestMapping("/bff/v1/admin/approval-forms/{formId}/versions")
public class ApprovalFormVersionController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final ObjectMapper objectMapper;

    public ApprovalFormVersionController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> list(AuthContext ctx, @PathVariable Long formId) {
        rlsAudit.applyRls(ctx);
        requireForm(ctx, formId, false);
        return jdbc.queryForList(
            "SELECT v.version_id, v.version_no, v.status, v.created_by, v.created_at_utc, v.published_at_utc, v.schema_json::text AS schema_json, " +
            "v.origin, v.source_file_name, " +
            "(v.version_id = f.current_version_id) AS is_current " +
            "FROM approval_form_versions v JOIN approval_form_templates f ON f.form_id = v.form_id WHERE v.form_id = ? ORDER BY v.version_no DESC",
            formId);
    }

    /** DRAFT 생성: schema 가 없으면 현재 게시 버전을 복제한다 */
    @PostMapping
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> create(AuthContext ctx, @PathVariable Long formId, @RequestBody(required = false) Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        requireForm(ctx, formId, true);
        String schemaJson = req != null && req.get("schema") != null
            ? validated(req.get("schema"))
            : jdbc.queryForObject("SELECT schema_json::text FROM approval_form_templates WHERE form_id = ?", String.class, formId);
        Map<String, Object> created = insertDraft(jdbc, formId, schemaJson, ctx.userId(), "MANUAL", null);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + created.get("versionNo"), "ADMIN_MANAGE", "ALLOW");
        return created;
    }

    /**
     * DRAFT 버전 추가 (직접 설계·v1 변환·HTML 가져오기 공용). 호출자가 양식 관리 권한·정의 검증·양식 행 잠금을 마친 트랜잭션에서 부른다.
     * origin: MANUAL / V1_UPGRADE / HTML_IMPORT (DB CHECK 와 같음)
     */
    public static Map<String, Object> insertDraft(JdbcTemplate jdbc, long formId, String schemaJson, String userId, String origin, String sourceFileName) {
        int versionNo = nextVersionNo(jdbc, formId);
        Long versionId = jdbc.queryForObject(
            "INSERT INTO approval_form_versions (form_id, version_no, schema_json, status, created_by, origin, source_file_name) " +
            "VALUES (?, ?, ?::jsonb, 'DRAFT', ?, ?, ?) RETURNING version_id",
            Long.class, formId, versionNo, schemaJson, userId, origin, sourceFileName);
        touch(jdbc, formId, userId);
        return result(versionId, versionNo, "DRAFT");
    }

    /** 양식 관리 목록의 마지막 수정자·일시 */
    public static void touch(JdbcTemplate jdbc, long formId, String userId) {
        jdbc.update("UPDATE approval_form_templates SET updated_by = ?, updated_at_utc = now() WHERE form_id = ?", userId, formId);
    }

    @PutMapping("/{versionId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> update(AuthContext ctx, @PathVariable Long formId, @PathVariable Long versionId, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        requireForm(ctx, formId, true);
        Map<String, Object> v = requireVersion(formId, versionId);
        if (!"DRAFT".equals(v.get("status"))) throw new ResponseStatusException(HttpStatus.CONFLICT, "게시·폐기된 버전은 고칠 수 없습니다. 새 버전을 만드세요.");
        if (req.get("schema") == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "양식 정의(schema)가 필요합니다.");
        jdbc.update("UPDATE approval_form_versions SET schema_json = ?::jsonb WHERE version_id = ? AND status = 'DRAFT'", validated(req.get("schema")), versionId);
        touch(jdbc, formId, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + v.get("version_no"), "ADMIN_MANAGE", "ALLOW");
        return result(versionId, ((Number) v.get("version_no")).intValue(), "DRAFT");
    }

    /** 게시: 새 기안의 기준(current)이 되고, 호환용 templates.schema_json 도 같은 값으로 바꾼다 */
    @PostMapping("/{versionId}/publish")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> publish(AuthContext ctx, @PathVariable Long formId, @PathVariable Long versionId) {
        rlsAudit.applyRls(ctx);
        requireForm(ctx, formId, true);
        Map<String, Object> v = requireVersion(formId, versionId);
        if (!"DRAFT".equals(v.get("status"))) throw new ResponseStatusException(HttpStatus.CONFLICT, "DRAFT 버전만 게시할 수 있습니다.");
        jdbc.update("UPDATE approval_form_versions SET status = 'PUBLISHED', published_at_utc = now() WHERE version_id = ?", versionId);
        makeCurrent(jdbc, formId, versionId);
        touch(jdbc, formId, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + v.get("version_no"), "ADMIN_MANAGE", "ALLOW");
        return result(versionId, ((Number) v.get("version_no")).intValue(), "PUBLISHED");
    }

    /** 폐기: 지금 쓰는(current) 버전은 폐기할 수 없다 (새 버전을 먼저 게시) */
    @PostMapping("/{versionId}/retire")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> retire(AuthContext ctx, @PathVariable Long formId, @PathVariable Long versionId) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> form = requireForm(ctx, formId, true);
        Map<String, Object> v = requireVersion(formId, versionId);
        if (!"PUBLISHED".equals(v.get("status")) || versionId.equals(asLong(form.get("current_version_id")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "지금 쓰는 버전이 아닌 게시 버전만 폐기할 수 있습니다.");
        }
        jdbc.update("UPDATE approval_form_versions SET status = 'RETIRED' WHERE version_id = ?", versionId);
        touch(jdbc, formId, ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + v.get("version_no"), "ADMIN_MANAGE", "ALLOW");
        return result(versionId, ((Number) v.get("version_no")).intValue(), "RETIRED");
    }

    /**
     * 기존 양식 관리 화면(POST·PUT /admin/approval-forms)의 정의 저장: 정의가 current 버전과 다르면 새 게시 버전으로 남긴다.
     * 호출자가 양식 관리 권한과 정의 검증을 이미 마친 같은 트랜잭션에서 부른다.
     */
    static void publishSchema(JdbcTemplate jdbc, long formId, String schemaJson, String userId) {
        List<Boolean> same = jdbc.queryForList(
            "SELECT v.schema_json = ?::jsonb FROM approval_form_templates f JOIN approval_form_versions v ON v.version_id = f.current_version_id WHERE f.form_id = ?",
            Boolean.class, schemaJson, formId);
        if (!same.isEmpty() && Boolean.TRUE.equals(same.get(0))) return;
        jdbc.queryForObject("SELECT form_id FROM approval_form_templates WHERE form_id = ? FOR UPDATE", Long.class, formId);
        Long versionId = jdbc.queryForObject(
            "INSERT INTO approval_form_versions (form_id, version_no, schema_json, status, created_by, published_at_utc) " +
            "VALUES (?, ?, ?::jsonb, 'PUBLISHED', ?, now()) RETURNING version_id",
            Long.class, formId, nextVersionNo(jdbc, formId), schemaJson, userId);
        makeCurrent(jdbc, formId, versionId);
        touch(jdbc, formId, userId);
    }

    private static void makeCurrent(JdbcTemplate jdbc, long formId, long versionId) {
        jdbc.update(
            "UPDATE approval_form_templates f SET current_version_id = v.version_id, schema_json = v.schema_json " +
            "FROM approval_form_versions v WHERE v.version_id = ? AND f.form_id = ? AND v.form_id = f.form_id",
            versionId, formId);
    }

    private static int nextVersionNo(JdbcTemplate jdbc, long formId) {
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0) FROM approval_form_versions WHERE form_id = ?", Integer.class, formId);
        return (max == null ? 0 : max) + 1;
    }

    /** 양식은 전사(ALL)·활성 법인 것만 보이고, 관리 권한은 DB 의 양식 법인으로 판정. 쓰기면 양식 행을 잠가 버전 번호 경합을 막는다 */
    private Map<String, Object> requireForm(AuthContext ctx, Long formId, boolean lock) {
        List<Map<String, Object>> forms = jdbc.queryForList(
            "SELECT company_code, current_version_id FROM approval_form_templates WHERE form_id = ? AND company_code IN ('ALL', ?)" + (lock ? " FOR UPDATE" : ""),
            formId, ctx.activeCompanyCode());
        if (forms.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 양식을 찾을 수 없습니다.");
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", forms.get(0).get("company_code")));
        return forms.get(0);
    }

    private Map<String, Object> requireVersion(Long formId, Long versionId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT version_no, status FROM approval_form_versions WHERE version_id = ? AND form_id = ? FOR UPDATE", versionId, formId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "양식 버전을 찾을 수 없습니다.");
        return rows.get(0);
    }

    private String validated(Object schema) throws Exception {
        return objectMapper.writeValueAsString(ApprovalFormFields.validateDefinitions(objectMapper.valueToTree(schema)));
    }

    private static Long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static Map<String, Object> result(Long versionId, int versionNo, String status) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("versionId", versionId);
        out.put("versionNo", versionNo);
        out.put("status", status);
        return out;
    }
}
