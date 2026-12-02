package com.groupware.runtime.service;

import com.groupware.authz.audit.AuthzDenialRecorder;
import com.groupware.authz.model.AuthContext;
import org.springframework.stereotype.Component;

/**
 * [AOP 사전 검사 거부 → central_audit_logs 영구 기록]
 * - 업무 트랜잭션과 분리된 새 트랜잭션(REQUIRES_NEW)에 활성 법인 RLS를 다시 적용해 기록한다.
 *   거부 예외로 업무 트랜잭션이 롤백되거나 읽기 전용 트랜잭션이어도 기록이 남는다.
 * - 리소스 ID는 사전 검사 시점에 알 수 없어 "-"로 남기고, 거부 사유 코드는 detail_json에 남긴다.
 */
@Component
public class CentralAuditDenialRecorder implements AuthzDenialRecorder {

    private final DbAuditAndRlsSupport rlsAudit;

    public CentralAuditDenialRecorder(DbAuditAndRlsSupport rlsAudit) {
        this.rlsAudit = rlsAudit;
    }

    @Override
    public void recordDenial(AuthContext ctx, String serviceName, String resourceType, String action, String reasonCode) {
        rlsAudit.recordAuditIndependently(ctx, serviceName, resourceType, "-", action, "DENY", reasonCode);
    }
}
