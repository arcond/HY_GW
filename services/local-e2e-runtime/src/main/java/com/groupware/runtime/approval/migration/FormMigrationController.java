package com.groupware.runtime.approval.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.approval.ApprovalFormFields;
import com.groupware.runtime.approval.ApprovalFormVersionController;
import com.groupware.runtime.approval.ApprovalLineResolver;
import com.groupware.runtime.board.AttachmentValidator;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [S04] 구 양식 가져오기·v1 → v2 변환. 결과는 항상 DRAFT 버전이고 바로 게시하지 않는다.
 * - 보안 의도
 *   · 관리 권한은 대상 법인(가져오기)·DB 의 양식 법인(변환)으로 판정한다. 전사(ALL)는 SYSTEM_ADMIN 만.
 *   · 업로드 파일은 AttachmentValidator 변환 전용 검증(.html/.htm, 1MB, NUL 거부, 인코딩)을 모두 통과해야 하며,
 *     하나라도 거부되면 아무것도 만들지 않는다. 파일은 저장하지 않고 메모리에서 변환한 뒤 버린다.
 *   · 변환 결과는 ApprovalFormFields 검증을 거친 일반 텍스트 정의만 저장한다 (HTML 저장 금지).
 *   · 가져온 양식은 사용 중지 상태로 만든다. 초안을 게시하기 전에는 기안에 쓸 수 없다.
 */
@RestController
@RequestMapping("/bff/v1/admin/approval-forms")
public class FormMigrationController {

    static final int MAX_FILES = 20;
    private static final java.util.regex.Pattern CATEGORY_CODE = java.util.regex.Pattern.compile("^[A-Z0-9_]{1,50}$");
    /** 가져온 양식의 호환용 templates.schema_json (게시 전에는 기안에 쓰이지 않는다) */
    private static final String EMPTY_SCHEMA = "{\"fields\":[]}";

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver approvalLineResolver;

    public FormMigrationController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer,
                                   ObjectMapper objectMapper, ApprovalLineResolver approvalLineResolver) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.objectMapper = objectMapper;
        this.approvalLineResolver = approvalLineResolver;
    }

    /** HTML 양식 1~20개 → 파일마다 새 양식(사용 중지) + HTML_IMPORT DRAFT 버전. 응답은 파일별 변환 보고서 */
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> importForms(AuthContext ctx,
                                                 @RequestParam(value = "files", required = false) List<MultipartFile> files,
                                                 @RequestParam(required = false) String categoryCode,
                                                 @RequestParam(required = false) String companyCode) throws Exception {
        rlsAudit.applyRls(ctx);
        String active = ctx.activeCompanyCode();
        String company = companyCode == null || companyCode.isBlank() ? active : companyCode.trim().toUpperCase(Locale.ROOT);
        if (!"ALL".equals(company) && !active.equals(company)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "가져올 법인은 ALL 또는 현재 법인만 고를 수 있습니다.");
        }
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", company));
        if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "HTML 파일은 한 번에 1~" + MAX_FILES + "개 올릴 수 있습니다.");
        }
        Long categoryId = categoryId(company, categoryCode);

        // 1) 모든 파일을 먼저 검증한다 (하나라도 거부되면 아무것도 만들지 않음)
        List<String> htmls = new ArrayList<>();
        for (MultipartFile f : files) htmls.add(AttachmentValidator.validateFormHtml(f.getOriginalFilename(), f.getBytes()));

        String stepsJson = objectMapper.writeValueAsString(approvalLineResolver.normalizeTemplateSteps(company, null));
        String stamp = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            String name = files.get(i).getOriginalFilename().strip();
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("fileName", name);
            int dot = name.lastIndexOf('.');
            LegacyHtmlFormConverter.Result r = LegacyHtmlFormConverter.convert(htmls.get(i), dot > 0 ? name.substring(0, dot) : name);
            report.put("formName", r.title());
            report.put("fieldCount", r.fieldCount());
            report.put("warnings", r.warnings());
            String schemaJson;
            try {
                schemaJson = objectMapper.writeValueAsString(ApprovalFormFields.validateDefinitions(r.schema()));
            } catch (ResponseStatusException e) {
                // 변환기가 규칙에 맞추지 못한 경우: 이 파일만 실패로 보고 (다른 파일은 계속)
                report.put("error", "변환 결과가 양식 규칙에 맞지 않습니다: " + e.getReason());
                out.add(report);
                continue;
            }
            String formCode = uniqueCode(company, "IMP_" + stamp + "_" + (i + 1));
            Long formId = jdbc.queryForObject(
                "INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, " +
                "min_security_level, created_by, allow_trailing_agreement, active_yn, updated_by, updated_at_utc) " +
                "VALUES (?, ?, ?, ?, 'STANDARD', ?::jsonb, ?::jsonb, 'INTERNAL', ?, FALSE, FALSE, ?, now()) RETURNING form_id",
                Long.class, categoryId, company, formCode, r.title(), EMPTY_SCHEMA, stepsJson, ctx.userId(), ctx.userId());
            Map<String, Object> v = ApprovalFormVersionController.insertDraft(jdbc, formId, schemaJson, ctx.userId(), "HTML_IMPORT", name);
            rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + v.get("versionNo"), "ADMIN_MANAGE", "ALLOW");
            report.put("formId", formId);
            report.put("formCode", formCode);
            report.put("versionId", v.get("versionId"));
            out.add(report);
        }
        return out;
    }

    /**
     * v1 → v2 변환 (양식별 버튼은 formIds 1개, 일괄은 formIds 없이). 양식마다 V1_UPGRADE DRAFT 를 만든다.
     * 관리 권한 없는 양식·게시 버전 없음·이미 v2·본문 입력 양식·이미 초안 있음은 건너뛰고 이유를 보고한다.
     */
    @PostMapping("/upgrade-v2")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> upgradeToV2(AuthContext ctx, @RequestBody(required = false) Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String active = ctx.activeCompanyCode();
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", active));
        List<Long> ids = null;
        if (req != null && req.get("formIds") != null) {
            if (!(req.get("formIds") instanceof List<?> l) || l.isEmpty() || l.size() > 200) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "formIds 는 1~200개 양식 번호 목록입니다.");
            }
            ids = new ArrayList<>();
            for (Object o : l) {
                if (!(o instanceof Number n)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "양식 번호가 올바르지 않습니다.");
                ids.add(n.longValue());
            }
        }
        List<Object> args = new ArrayList<>(List.of(active));
        String idFilter = "";
        if (ids != null) {
            idFilter = " AND f.form_id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")";
            args.addAll(ids);
        }
        List<Map<String, Object>> forms = jdbc.queryForList(
            "SELECT f.form_id, f.company_code, f.form_name, f.current_version_id, cv.schema_json::text AS schema_json, " +
            "EXISTS (SELECT 1 FROM approval_form_versions d WHERE d.form_id = f.form_id AND d.status = 'DRAFT') AS has_draft " +
            "FROM approval_form_templates f LEFT JOIN approval_form_versions cv ON cv.version_id = f.current_version_id " +
            "WHERE f.company_code IN ('ALL', ?)" + idFilter + " ORDER BY f.form_id FOR UPDATE OF f",
            args.toArray());

        Map<String, Boolean> canManage = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> f : forms) {
            long formId = ((Number) f.get("form_id")).longValue();
            String company = String.valueOf(f.get("company_code"));
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("formId", formId);
            report.put("formName", f.get("form_name"));
            out.add(report);
            // 판정은 정책 엔진 그대로 (전사 양식은 SYSTEM_ADMIN 만). 일괄 처리라 거부는 건너뛰기로 보고한다
            if (!canManage.computeIfAbsent(company, c -> authorizer.evaluate(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", c)).allowed())) {
                report.put("skipped", "이 양식을 관리할 권한이 없습니다.");
                continue;
            }
            if (f.get("current_version_id") == null) {
                report.put("skipped", "게시된 버전이 없습니다.");
                continue;
            }
            if (Boolean.TRUE.equals(f.get("has_draft"))) {
                report.put("skipped", "이미 초안 버전이 있습니다. 초안을 게시하거나 정리한 뒤 다시 하세요.");
                continue;
            }
            LegacySchemaUpgrader.Result r = LegacySchemaUpgrader.upgrade(objectMapper.readTree(String.valueOf(f.get("schema_json"))));
            if (r.schema() == null) {
                report.put("skipped", r.skipReason());
                continue;
            }
            String schemaJson;
            try {
                schemaJson = objectMapper.writeValueAsString(ApprovalFormFields.validateDefinitions(r.schema()));
            } catch (ResponseStatusException e) {
                report.put("skipped", "변환 결과 검증 실패: " + e.getReason());
                continue;
            }
            Map<String, Object> v = ApprovalFormVersionController.insertDraft(jdbc, formId, schemaJson, ctx.userId(), "V1_UPGRADE", null);
            rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_FORM", formId + "/v" + v.get("versionNo"), "ADMIN_MANAGE", "ALLOW");
            report.put("versionId", v.get("versionId"));
            report.put("versionNo", v.get("versionNo"));
        }
        if (ids != null) {
            for (Long id : ids) {
                if (forms.stream().noneMatch(f -> ((Number) f.get("form_id")).longValue() == id)) {
                    Map<String, Object> report = new LinkedHashMap<>();
                    report.put("formId", id);
                    report.put("skipped", "양식을 찾을 수 없습니다.");
                    out.add(report);
                }
            }
        }
        return out;
    }

    /** 분류: 대상 법인에서 보이는 활성 분류 코드. 없으면 기본 분류(1) — 기존 양식 만들기와 같다 */
    private Long categoryId(String company, String code) {
        if (code == null || code.isBlank()) return 1L;
        String c = code.trim().toUpperCase(Locale.ROOT);
        if (!CATEGORY_CODE.matcher(c).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "분류 코드가 올바르지 않습니다.");
        List<Long> ids = jdbc.queryForList(
            "SELECT category_id FROM approval_form_categories WHERE category_code = ? AND active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "ORDER BY (company_code = ?) DESC LIMIT 1", Long.class, c, company, company);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "존재하지 않는 양식 분류입니다.");
        return ids.get(0);
    }

    private String uniqueCode(String company, String base) {
        String code = base;
        for (int n = 2; ; n++) {
            Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM approval_form_templates WHERE company_code = ? AND form_code = ?", Integer.class, company, code);
            if (dup == null || dup == 0) return code;
            code = base + "_" + n;
        }
    }
}
