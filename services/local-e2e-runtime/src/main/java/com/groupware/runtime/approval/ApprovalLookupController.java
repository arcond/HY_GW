package com.groupware.runtime.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [전자결재] 양식 조회 항목(app_lookup·user·dept)의 후보 검색과 저장 값 확인.
 * - 보안 의도: source 별 서버 상수 쿼리만 쓴다 (임의 SQL·컬럼 지정 불가). 결과는 RLS(활성 법인) 안에서,
 *   결재 문서는 내가 관여한 문서(문서함 ALL 조건)만 준다.
 * - 저장할 때 클라이언트가 보낸 표시 이름은 버리고, id 로 다시 조회해 권한·존재를 확인한 뒤 서버 값으로 채운다.
 * - shortcut: 대외비 문서는 조회 대상에서 아예 뺀다(제목 검색으로 존재를 알아내는 것 차단), 대외비 연결이 필요해지면 열람 판정(participants)을 붙인다.
 */
@RestController
@RequestMapping("/bff/v1/approvals")
public class ApprovalLookupController {

    private static final int MAX_RESULTS = 20;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;

    public ApprovalLookupController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
    }

    /** 조회 후보 (최대 20건): [{id, display}] */
    @GetMapping("/lookup")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> lookup(AuthContext ctx, @RequestParam String source, @RequestParam(defaultValue = "") String q) {
        rlsAudit.applyRls(ctx);
        if (q.length() > 50) throw bad("검색어는 50자 이내로 입력하세요.");
        return search(ctx, source, q.trim(), null, null);
    }

    /**
     * source 별 허용 쿼리. id 가 있으면 그 한 건만 (저장 값 확인). status 는 approval_document 의 양식 filter (서버 상수).
     * 호출자가 applyRls 를 이미 한 트랜잭션 안에서 부른다.
     */
    List<Map<String, Object>> search(AuthContext ctx, String source, String q, String id, String status) {
        String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        String company = ctx.activeCompanyCode();
        return switch (source) {
            case "erp_user" -> jdbc.queryForList(
                "SELECT DISTINCT u.user_id AS id, u.full_name || COALESCE(' ' || u.position_title, '') AS display " +
                "FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
                "WHERE a.company_code = ? AND u.account_status = 'ACTIVE' AND " + ApprovalLineResolver.VALID_ASSIGNMENT + " AND " +
                (id != null ? "u.user_id = ?" : "(u.full_name ILIKE ? OR u.user_id ILIKE ?)") + " ORDER BY display LIMIT " + MAX_RESULTS,
                id != null ? new Object[] {company, id} : new Object[] {company, like, like});
            case "erp_department" -> jdbc.queryForList(
                "SELECT dept_id AS id, dept_name AS display FROM erp_departments WHERE company_code = ? AND active_yn = TRUE AND " +
                (id != null ? "dept_id = ?" : "dept_name ILIKE ?") + " ORDER BY dept_name LIMIT " + MAX_RESULTS,
                company, id != null ? id : like);
            case "approval_document" -> {
                String condition = ApprovalController.BOX_CONDITIONS.get("ALL");
                List<Object> args = new ArrayList<>(List.of(ApprovalController.bindArgs(ctx, condition)));
                String extra;
                if (id != null) {
                    try {
                        args.add(Long.parseLong(id));
                    } catch (NumberFormatException e) {
                        yield List.of();
                    }
                    extra = "d.doc_id = ?";
                } else {
                    args.add(like);
                    args.add(like);
                    extra = "(d.doc_no ILIKE ? OR d.title ILIKE ?)";
                }
                if (status != null) {
                    args.add(status);
                    extra += " AND d.status = ?";
                }
                yield jdbc.queryForList(
                    "SELECT d.doc_id::text AS id, d.doc_no || ' ' || d.title AS display FROM approval_documents d " +
                    "WHERE d.company_code = ? AND " + ApprovalController.bindSql(condition) + " AND d.security_level <> 'CONFIDENTIAL' AND " +
                    extra + " ORDER BY d.doc_id DESC LIMIT " + MAX_RESULTS, args.toArray());
            }
            default -> throw bad("지원하지 않는 조회 대상입니다: " + source);
        };
    }

    /**
     * 저장 값 확인 (기안 저장·상신, 결재 단계 수정). fields 를 제자리에서 서버 값으로 바꾼다.
     * - user/dept/app_lookup: 활성 법인의 재직자·활성 부서·내가 볼 수 있는 문서만, 표시 이름은 DB 값
     * - file: 이 문서의 첨부 번호만 (첨부는 임시 저장 문서에만 올릴 수 있어 새 문서는 비어 있어야 한다)
     */
    void resolveRefs(AuthContext ctx, List<JsonNode> defs, Map<String, Object> fields, Long docId) {
        for (JsonNode d : defs) {
            String key = d.path("key").asText();
            String label = d.path("label").asText(key);
            Object v = fields.get(key);
            if (v == null) continue;
            switch (d.path("type").asText()) {
                case "user" -> fields.put(key, one(ctx, "erp_user", v, null, label, false));
                case "dept" -> fields.put(key, one(ctx, "erp_department", v, null, label, false));
                case "app_lookup" -> {
                    String source = d.path("lookup").path("source").asText();
                    String status = d.path("lookup").path("filter").path("status").asText(null);
                    if (v instanceof List<?> items) {
                        List<Map<String, Object>> out = new ArrayList<>();
                        for (Object item : items) out.add(one(ctx, source, item, status, label, true));
                        fields.put(key, out);
                    } else {
                        fields.put(key, one(ctx, source, v, status, label, true));
                    }
                }
                case "file" -> {
                    List<?> ids = (List<?>) v;
                    if (docId == null) throw bad(label + ": 첨부는 임시 저장한 뒤 올릴 수 있습니다.");
                    for (Object fileId : ids) {
                        Integer n = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM approval_attachments WHERE doc_id = ? AND file_id = ?", Integer.class, docId, fileId);
                        if (n == null || n == 0) throw bad(label + ": 이 문서의 첨부가 아닙니다.");
                    }
                }
                default -> { }
            }
        }
    }

    private Map<String, Object> one(AuthContext ctx, String source, Object v, String status, String label, boolean withSource) {
        String id = String.valueOf(((Map<?, ?>) v).get("id"));
        List<Map<String, Object>> rows = search(ctx, source, "", id, status);
        if (rows.isEmpty()) throw bad(label + ": 선택할 수 없는 값입니다.");
        Map<String, Object> out = new LinkedHashMap<>();
        if (withSource) out.put("source", source);
        out.put("id", id);
        out.put("display", rows.get(0).get("display"));
        return out;
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
