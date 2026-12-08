package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [전자결재 S01] 결재 역할 → 부서 매핑 (approval_role_depts). 예) GA_TEAM = 이 법인의 총무팀.
 * 결재선 단계 {"role":"GA_TEAM"} 은 매핑된 부서의 부서장으로 풀린다. 활성 법인 관리자만, 같은 법인 활성 부서만.
 */
@RestController
@RequestMapping("/bff/v1/admin/approval-role-depts")
public class ApprovalRoleDeptController {

    private static final String ROLE_PATTERN = "^[A-Z_]{2,50}$";
    /** 조직 계층으로 찾는 기본 역할은 매핑할 수 없다 (의미가 바뀌면 기존 양식 결재선이 달라진다) */
    private static final List<String> RESERVED = List.of("DEPT_HEAD", "ENTITY_HEAD", "EMPLOYEE", "USER", "HR_ADMIN");

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final ApprovalLineResolver resolver;

    public ApprovalRoleDeptController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer, ApprovalLineResolver resolver) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.resolver = resolver;
    }

    @GetMapping
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> list(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", ctx.activeCompanyCode()));
        return jdbc.queryForList(
            "SELECT r.role_code, r.dept_id, d.dept_name, r.updated_by, r.updated_at_utc FROM approval_role_depts r " +
            "LEFT JOIN erp_departments d ON d.dept_id = r.dept_id AND d.company_code = r.company_code " +
            "WHERE r.company_code = ? ORDER BY r.role_code", ctx.activeCompanyCode());
    }

    /** {roleCode, deptId}: deptId 가 비어 있으면 매핑 삭제 */
    @PutMapping
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public Map<String, Object> put(AuthContext ctx, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        authorizer.require(ctx, "APPROVAL_FORM", "ADMIN_MANAGE", Map.of("company_code", ctx.activeCompanyCode()));
        String role = String.valueOf(req.getOrDefault("roleCode", "")).trim().toUpperCase(Locale.ROOT);
        if (!role.matches(ROLE_PATTERN) || RESERVED.contains(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "매핑할 수 없는 역할 코드입니다: " + role);
        }
        String dept = req.get("deptId") instanceof String s ? s.trim() : "";
        if (dept.isEmpty()) {
            jdbc.update("DELETE FROM approval_role_depts WHERE company_code = ? AND role_code = ?", ctx.activeCompanyCode(), role);
        } else {
            resolver.requireActiveDept(ctx.activeCompanyCode(), dept, "매핑 부서");
            jdbc.update(
                "INSERT INTO approval_role_depts (company_code, role_code, dept_id, updated_by) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (company_code, role_code) DO UPDATE SET dept_id = EXCLUDED.dept_id, updated_by = EXCLUDED.updated_by, updated_at_utc = now()",
                ctx.activeCompanyCode(), role, dept, ctx.userId());
        }
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_ROLE_DEPT", role, "ADMIN_MANAGE", "ALLOW");
        return Map.of("roleCode", role, "deptId", dept);
    }
}
