package com.groupware.runtime.service;

import com.groupware.authz.model.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * [4계층 PostgreSQL RLS 세션 설정 + 중앙 감사 로그 영구 기록 헬퍼]
 */
@Component
public class DbAuditAndRlsSupport {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate independentTx;

    public DbAuditAndRlsSupport(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.independentTx = new TransactionTemplate(txManager);
        this.independentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 트랜잭션 시작 시 현재 법인 코드와 전사(ALL) 쓰기 허용 여부를 PostgreSQL RLS 세션 변수에 주입.
     * set_config(..., true)는 트랜잭션 범위이므로 반드시 @Transactional 메서드 안에서 호출한다.
     */
    public void applyRls(AuthContext ctx) {
        String companyCode = ctx.activeCompanyCode();
        if (companyCode == null || !companyCode.matches("^[A-Z]{2,10}$")) {
            throw new IllegalArgumentException("유효하지 않은 법인 코드: " + companyCode);
        }
        boolean globalWrite = ctx.hasAnyRole(List.of("SYSTEM_ADMIN"));
        jdbc.queryForObject("SELECT set_config('app.current_company_code', ?, true)", String.class, companyCode);
        jdbc.queryForObject("SELECT set_config('app.allow_global_write', ?, true)", String.class, globalWrite ? "on" : "off");
    }

    /**
     * 업무 트랜잭션과 분리된 새 트랜잭션(REQUIRES_NEW)으로 감사 로그를 기록한다.
     * - 거부(DENY) 직후 예외로 업무 트랜잭션이 롤백돼도 감사 기록은 남는다.
     * - 읽기 전용 트랜잭션(@Transactional(readOnly = true)) 안에서도 INSERT가 가능하다.
     * - 새 트랜잭션에는 RLS 세션 변수가 없으므로 여기서 다시 주입한다.
     */
    public void recordAuditIndependently(AuthContext ctx, String service, String resourceType, String resourceId, String action, String decision) {
        recordAuditIndependently(ctx, service, resourceType, resourceId, action, decision, null);
    }

    /** 거부 사유 코드(reasonCode)를 detail_json.reason 에 함께 남기는 독립 트랜잭션 기록 */
    public void recordAuditIndependently(AuthContext ctx, String service, String resourceType, String resourceId,
                                         String action, String decision, String reasonCode) {
        independentTx.executeWithoutResult(status -> {
            applyRls(ctx);
            insert(ctx, service, resourceType, resourceId, action, decision, reasonCode);
        });
    }

    /** central_audit_logs 테이블에 UTC 표준 감사 로그 영구 기록 (호출한 트랜잭션에 참여) */
    public void recordAudit(AuthContext ctx, String service, String resourceType, String resourceId, String action, String decision) {
        insert(ctx, service, resourceType, resourceId, action, decision, null);
    }

    private void insert(AuthContext ctx, String service, String resourceType, String resourceId,
                        String action, String decision, String reasonCode) {
        // detail_json은 파라미터 바인딩으로만 구성 (사유 코드 문자열을 SQL/JSON에 직접 이어 붙이지 않음)
        jdbc.update(
            "INSERT INTO central_audit_logs (trace_id, actor_user_id, company_code, source_ip, edge_region, service_name, resource_type, resource_id, action_code, decision, detail_json) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ?::text IS NULL THEN '{}'::jsonb ELSE jsonb_build_object('reason', ?::text) END)",
            ctx.traceId(), ctx.userId(), ctx.activeCompanyCode(), ctx.sourceIp(),
            ctx.edgeRegion(), service, resourceType, resourceId, action, decision, reasonCode, reasonCode
        );
    }
}
