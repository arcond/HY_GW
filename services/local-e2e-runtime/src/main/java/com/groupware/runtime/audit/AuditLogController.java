package com.groupware.runtime.audit;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * [중앙 감사 로그 조회] 관리자 전용
 * - 보안 의도: RLS로 활성 법인 감사 로그만 보인다. 법인 관리자는 다른 법인 기록을 볼 수 없다.
 */
@RestController
@RequestMapping("/bff/v1/admin")
public class AuditLogController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;

    public AuditLogController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
    }

    @GetMapping("/audit-logs")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_FORM", action = "ADMIN_MANAGE")
    public List<Map<String, Object>> listAuditLogs(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        return jdbc.queryForList(
            "SELECT audit_id, occurred_utc, actor_user_id, company_code, source_ip, service_name, resource_type, resource_id, action_code, decision " +
            "FROM central_audit_logs ORDER BY audit_id DESC LIMIT 30"
        );
    }
}
