package com.groupware.runtime.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * [결재 정보 창] 조직도, 양식 기본 결재선 미리 보기, 나의 결재선.
 * - 모두 활성 법인(RLS) 안에서만. 사람 검증 규칙은 ApprovalLineResolver 와 같다.
 * - 나의 결재선은 본인 것만 보고·저장하고·지운다 (owner_user_id = 로그인 사용자).
 */
@RestController
@RequestMapping("/bff/v1/approvals")
public class ApprovalLineController {

    static final int MAX_PERSONAL_LINES = 20;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ObjectMapper objectMapper;
    private final ApprovalLineResolver resolver;

    public ApprovalLineController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ObjectMapper objectMapper,
                                  ApprovalLineResolver resolver) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.objectMapper = objectMapper;
        this.resolver = resolver;
    }

    /** 조직도: 활성 법인의 부서 트리 + 재직자(직위명 포함) */
    @GetMapping("/org")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> org(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        return resolver.listOrg(ctx.activeCompanyCode());
    }

    /** 양식 기본 결재선을 로그인 사용자(기안자) 기준으로 실제 사람으로 풀어서 보여 준다 */
    @GetMapping("/forms/{formId}/default-line")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> defaultLine(AuthContext ctx, @PathVariable Long formId) {
        rlsAudit.applyRls(ctx);
        List<String> steps = jdbc.queryForList(
            "SELECT default_steps_json::text FROM approval_form_templates WHERE form_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            String.class, formId, ctx.activeCompanyCode());
        if (steps.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "현재 법인에서 사용할 수 없는 결재 양식입니다.");
        }
        List<Map<String, Object>> line = new ArrayList<>();
        for (ApprovalLineResolver.ResolvedStep s : resolver.resolve(ctx.activeCompanyCode(), ctx.userId(), ctx.activeDeptId(), steps.get(0))) {
            line.add(Map.of("type", s.stepType(), "userId", s.approverUserId(), "role", s.role()));
        }
        return Map.of("formId", formId, "line", line);
    }

    @GetMapping("/my-lines")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public List<Map<String, Object>> myLines(AuthContext ctx) throws Exception {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT line_id, line_name, line_json::text AS line_json, updated_utc FROM personal_approval_lines " +
            "WHERE company_code = ? AND owner_user_id = ? ORDER BY line_name",
            ctx.activeCompanyCode(), ctx.userId());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("lineId", r.get("line_id"));
            item.put("name", r.get("line_name"));
            item.putAll(objectMapper.readValue(String.valueOf(r.get("line_json")), Map.class));
            item.put("updatedUtc", r.get("updated_utc"));
            out.add(item);
        }
        return out;
    }

    /** 저장(같은 이름이면 덮어씀). 저장 시점에도 사람 검증을 거친다 */
    @PostMapping("/my-lines")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> saveMyLine(AuthContext ctx, @RequestBody Map<String, Object> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String name = req.get("name") instanceof String s ? s.trim() : "";
        if (name.isEmpty() || name.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선 이름은 1~100자여야 합니다.");
        }
        List<ApprovalLineResolver.LineEntry> entries = resolver.parseLine(ctx.activeCompanyCode(), ctx.userId(), req.get("entries"));
        String mode = ApprovalLineResolver.isParallel(req.get("agreementMode")) ? "PARALLEL" : "SEQUENTIAL";
        String json = objectMapper.writeValueAsString(Map.of(
            "entries", entries.stream().map(e -> Map.of("type", e.type(), "userId", e.userId())).toList(),
            "agreementMode", mode));
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM personal_approval_lines WHERE company_code = ? AND owner_user_id = ? AND line_name <> ?",
            Integer.class, ctx.activeCompanyCode(), ctx.userId(), name);
        if (count != null && count >= MAX_PERSONAL_LINES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "나의 결재선은 " + MAX_PERSONAL_LINES + "개까지 저장할 수 있습니다.");
        }
        Long id = jdbc.queryForObject(
            "INSERT INTO personal_approval_lines (company_code, owner_user_id, line_name, line_json) VALUES (?, ?, ?, ?::jsonb) " +
            "ON CONFLICT (company_code, owner_user_id, line_name) DO UPDATE SET line_json = EXCLUDED.line_json, updated_utc = NOW() " +
            "RETURNING line_id",
            Long.class, ctx.activeCompanyCode(), ctx.userId(), name, json);
        rlsAudit.recordAudit(ctx, "approval-service", "PERSONAL_APPROVAL_LINE", String.valueOf(id), "SAVE", "ALLOW");
        return Map.of("lineId", id, "name", name);
    }

    @DeleteMapping("/my-lines/{lineId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> deleteMyLine(AuthContext ctx, @PathVariable Long lineId) {
        rlsAudit.applyRls(ctx);
        int n = jdbc.update("DELETE FROM personal_approval_lines WHERE line_id = ? AND company_code = ? AND owner_user_id = ?",
            lineId, ctx.activeCompanyCode(), ctx.userId());
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재선을 찾을 수 없습니다.");
        }
        rlsAudit.recordAudit(ctx, "approval-service", "PERSONAL_APPROVAL_LINE", String.valueOf(lineId), "DELETE", "ALLOW");
        return Map.of("lineId", lineId, "deleted", true);
    }
}
