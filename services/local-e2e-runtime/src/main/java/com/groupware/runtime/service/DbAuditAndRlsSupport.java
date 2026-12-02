package com.groupware.runtime.service;

import com.groupware.authz.model.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * [4계층 PostgreSQL RLS 세션 설정 + 중앙 감사 로그 영구 기록 헬퍼]
 */
@Component
public class DbAuditAndRlsSupport {
    private final JdbcTemplate jdbc;

    public DbAuditAndRlsSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 트랜잭션 시작 시 현재 법인 코드를 PostgreSQL RLS 세션 변수에 주입 */
    public void applyRls(String companyCode) {
        if (companyCode == null || !companyCode.matches("^[A-Z]{2,10}$")) {
            throw new IllegalArgumentException("유효하지 않은 법인 코드: " + companyCode);
        }
        jdbc.queryForObject("SELECT set_config('app.current_company_code', ?, true)", String.class, companyCode);
    }

    /** central_audit_logs 테이블에 UTC 표준 감사 로그 영구 기록 */
    public void recordAudit(AuthContext ctx, String service, String resourceType, String resourceId, String action, String decision) {
        jdbc.update(
            "INSERT INTO central_audit_logs (trace_id, actor_user_id, company_code, source_ip, edge_region, service_name, resource_type, resource_id, action_code, decision, detail_json) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '{}'::jsonb)",
            ctx.traceId(), ctx.userId(), ctx.activeCompanyCode(), ctx.sourceIp(),
            ctx.edgeRegion(), service, resourceType, resourceId, action, decision
        );
    }
}
