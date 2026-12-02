package com.groupware.authz.engine;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [4단계 하이브리드 권한 판정 엔진]
 * 1) 법인 격리(Tenant Scope) -> 2) 겸직 법인 허용 여부 -> 3) 직책/관리자 RBAC -> 4) 대외비/사내망 ABAC
 */
@Component
public class EmbeddedHybridPolicyEvaluator implements PolicyEvaluator {

    private static final Set<String> READ_ONLY_ACTIONS = Set.of("READ", "DOWNLOAD");

    @Override
    public AuthzDecision evaluate(AuthContext ctx, String resourceType, String action, Map<String, Object> resourceAttrs) {
        if (ctx == null || ctx.userId() == null) {
            return AuthzDecision.deny("UNAUTHENTICATED", "인증 컨텍스트가 존재하지 않습니다.");
        }

        if (resourceAttrs == null) resourceAttrs = Map.of();

        // 1~2단계: 법인 격리 및 겸직 허용 법인 검증
        // - 리소스 법인은 반드시 "현재 활성 법인"이어야 한다 (겸직자라도 법인 전환 후에만 접근).
        // - "ALL"(전사 공통) 리소스는 조회/다운로드만 허용하고, 변경은 SYSTEM_ADMIN만 가능하다.
        String targetCompany = String.valueOf(resourceAttrs.getOrDefault("company_code", ctx.activeCompanyCode()));
        if ("ALL".equals(targetCompany)) {
            boolean readOnly = READ_ONLY_ACTIONS.contains(action);
            if (!readOnly && !ctx.hasAnyRole(List.of("SYSTEM_ADMIN"))) {
                return AuthzDecision.deny("TENANT_GLOBAL_WRITE_DENY", "전사 공통(ALL) 데이터 변경은 시스템 관리자만 가능합니다.");
            }
        } else if (!targetCompany.equals(ctx.activeCompanyCode()) || !ctx.canAccessCompany(targetCompany)) {
            return AuthzDecision.deny("TENANT_ISOLATION_DENY", "타 법인(" + targetCompany + ") 데이터 접근이 차단되었습니다.");
        }

        // 3단계: 관리자 동적 추가(전자결재 양식 / 게시판) RBAC 검증
        if ("ADMIN_MANAGE".equals(action)) {
            if (!ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"))) {
                return AuthzDecision.deny("RBAC_ADMIN_REQUIRED", "활성 법인의 관리자(SYSTEM_ADMIN 또는 해당 법인 HR_ADMIN) 권한이 필요합니다.");
            }
            return AuthzDecision.allow("RBAC_ADMIN_OK");
        }

        // 사전 검사(AOP)는 여기까지만 판정한다. 리소스 보안등급을 모르는 상태에서 INTERNAL로 가정하면
        // 사외망의 PUBLIC 문서 다운로드까지 막히므로, 리소스 단위 ABAC는 서비스의 재판정에 맡긴다.
        if (Boolean.TRUE.equals(resourceAttrs.get(PRECHECK_ATTR))) {
            return AuthzDecision.allow("PRECHECK_TENANT_RBAC_PASS");
        }

        // 결재 승인: 직책(DEPT_HEAD 등)만으로는 승인할 수 없다. 리소스 단위 판정 시 반드시
        // 현재 단계 결재자(또는 유효한 대결자) 목록(approver_ids)에 포함되어야 한다.
        // (사전 검사 단계에는 approver_ids가 없으며, 서비스가 문서를 조회한 뒤 다시 판정한다.)
        if ("APPROVAL_DOC".equals(resourceType) && "APPROVE".equals(action) && resourceAttrs.containsKey("approver_ids")) {
            if (!isInCollection(ctx.userId(), resourceAttrs.get("approver_ids"))) {
                return AuthzDecision.deny("RBAC_APPROVER_REQUIRED", "현재 단계의 지정 결재자 또는 유효한 대결자가 아닙니다.");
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
