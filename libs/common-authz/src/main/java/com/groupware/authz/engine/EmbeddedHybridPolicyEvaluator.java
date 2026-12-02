package com.groupware.authz.engine;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * [4단계 하이브리드 권한 판정 엔진]
 * 1) 법인 격리(Tenant Scope) -> 2) 겸직 법인 허용 여부 -> 3) 직책/관리자 RBAC -> 4) 대외비/사내망 ABAC
 */
@Component
public class EmbeddedHybridPolicyEvaluator implements PolicyEvaluator {

    @Override
    public AuthzDecision evaluate(AuthContext ctx, String resourceType, String action, Map<String, Object> resourceAttrs) {
        if (ctx == null || ctx.userId() == null) {
            return AuthzDecision.deny("UNAUTHENTICATED", "인증 컨텍스트가 존재하지 않습니다.");
        }

        // 1~2단계: 법인 격리 및 겸직 허용 법인 검증
        String targetCompany = String.valueOf(resourceAttrs.getOrDefault("company_code", ctx.activeCompanyCode()));
        if (!ctx.canAccessCompany(targetCompany)) {
            return AuthzDecision.deny("TENANT_ISOLATION_DENY", "타 법인(" + targetCompany + ") 데이터 접근이 차단되었습니다.");
        }

        // 3단계: 관리자 동적 추가(전자결재 양식 / 게시판) RBAC 검증
        if ("ADMIN_MANAGE".equals(action)) {
            if (!ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"))) {
                return AuthzDecision.deny("RBAC_ADMIN_REQUIRED", "관리자(SYSTEM_ADMIN) 권한이 필요합니다.");
            }
            return AuthzDecision.allow("RBAC_ADMIN_OK");
        }

        if ("APPROVAL_DOC".equals(resourceType) && "APPROVE".equals(action)) {
            boolean isDesignated = isInCollection(ctx.userId(), resourceAttrs.get("approver_ids"));
            if (!isDesignated && !ctx.hasAnyRole(List.of("DEPT_HEAD", "ENTITY_HEAD"))) {
                return AuthzDecision.deny("RBAC_APPROVER_REQUIRED", "결재 승인 직책 또는 지정 결재자가 아닙니다.");
            }
        }

        // 4단계: 문서·데이터 동적 통제 (ABAC)
        String securityLevel = String.valueOf(resourceAttrs.getOrDefault("security_level", "INTERNAL"));
        if ("CONFIDENTIAL".equalsIgnoreCase(securityLevel)) {
            if (!"REGULAR".equalsIgnoreCase(ctx.employmentType()) || !ctx.internalNetwork()) {
                return AuthzDecision.deny("ABAC_CONFIDENTIAL_ENV_DENY", "대외비 문서는 정규직 + 사내망/VPN 접속 시에만 열람 가능합니다.");
            }
            boolean isViewer = isInCollection(ctx.userId(), resourceAttrs.get("authorized_user_ids"));
            if (!isViewer && !ctx.hasAnyRole(List.of("SYSTEM_ADMIN"))) {
                return AuthzDecision.deny("ABAC_CONFIDENTIAL_ACL_DENY", "대외비 문서의 인가된 결재선/열람자가 아닙니다.");
            }
        }

        if ("DOWNLOAD".equals(action) && !ctx.internalNetwork() && !"PUBLIC".equalsIgnoreCase(securityLevel)) {
            return AuthzDecision.deny("ABAC_EXTERNAL_DOWNLOAD_DENY", "사외망에서는 내부/대외비 첨부파일 다운로드가 차단됩니다.");
        }

        return AuthzDecision.allow("HYBRID_RBAC_ABAC_PASS");
    }

    private boolean isInCollection(String userId, Object obj) {
        return obj instanceof Collection<?> col && col.contains(userId);
    }
}
