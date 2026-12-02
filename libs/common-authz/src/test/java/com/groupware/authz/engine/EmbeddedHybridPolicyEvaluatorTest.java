package com.groupware.authz.engine;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 정책 엔진 보안 회귀 테스트.
 * 법인 격리, 전사(ALL) 쓰기 제한, 관리자 RBAC, 결재자 지정, 대외비 ABAC 규칙이 약화되면 실패한다.
 */
class EmbeddedHybridPolicyEvaluatorTest {

    private final EmbeddedHybridPolicyEvaluator evaluator = new EmbeddedHybridPolicyEvaluator();

    private static AuthContext ctx(String user, String company, Set<String> roles, boolean internal) {
        return new AuthContext(user, "E1", company, Set.of("KR", "VN"), "D1", roles, "REGULAR",
            "10.0.0.1", "KR_HQ", internal, "trace-0001");
    }

    @Test
    void 타법인_리소스는_차단된다() {
        AuthzDecision d = evaluator.evaluate(ctx("u", "KR", Set.of("EMPLOYEE"), true),
            "APPROVAL_DOC", "READ", Map.of("company_code", "VN"));
        assertThat(d.allowed()).isFalse();
        assertThat(d.reasonCode()).isEqualTo("TENANT_ISOLATION_DENY");
    }

    @Test
    void 겸직이_없는_법인은_활성법인이어도_차단된다() {
        AuthContext c = new AuthContext("u", "E1", "CN", Set.of("KR"), "D1", Set.of("EMPLOYEE"), "REGULAR",
            "10.0.0.1", "KR_HQ", true, "trace-0001");
        assertThat(evaluator.evaluate(c, "BOARD_POST", "READ", Map.of("company_code", "CN")).allowed()).isFalse();
    }

    @Test
    void 전사ALL_데이터는_조회만_허용되고_변경은_SYSTEM_ADMIN만() {
        AuthContext employee = ctx("u", "KR", Set.of("EMPLOYEE", "HR_ADMIN"), true);
        assertThat(evaluator.evaluate(employee, "BOARD_POST", "READ", Map.of("company_code", "ALL")).allowed()).isTrue();
        assertThat(evaluator.evaluate(employee, "BOARD_POST", "CREATE", Map.of("company_code", "ALL")).reasonCode())
            .isEqualTo("TENANT_GLOBAL_WRITE_DENY");
        AuthContext sysAdmin = ctx("a", "KR", Set.of("EMPLOYEE", "SYSTEM_ADMIN"), true);
        assertThat(evaluator.evaluate(sysAdmin, "BOARD_POST", "CREATE", Map.of("company_code", "ALL")).allowed()).isTrue();
    }

    @Test
    void 관리기능은_관리자역할이_필요하다() {
        assertThat(evaluator.evaluate(ctx("u", "KR", Set.of("EMPLOYEE", "DEPT_HEAD"), true),
            "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", "KR")).reasonCode()).isEqualTo("RBAC_ADMIN_REQUIRED");
        assertThat(evaluator.evaluate(ctx("h", "KR", Set.of("EMPLOYEE", "HR_ADMIN"), true),
            "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", "KR")).allowed()).isTrue();
        // 관리자라도 활성 법인이 아닌 법인은 관리할 수 없다
        assertThat(evaluator.evaluate(ctx("h", "KR", Set.of("EMPLOYEE", "HR_ADMIN"), true),
            "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", "VN")).allowed()).isFalse();
    }

    @Test
    void 승인은_지정결재자만_가능하고_역할로_우회할수_없다() {
        Map<String, Object> attrs = Map.of("company_code", "KR", "approver_ids", List.of("ceo.kr"));
        assertThat(evaluator.evaluate(ctx("admin.kr", "KR", Set.of("EMPLOYEE", "SYSTEM_ADMIN", "DEPT_HEAD"), true),
            "APPROVAL_DOC", "APPROVE", attrs).reasonCode()).isEqualTo("RBAC_APPROVER_REQUIRED");
        assertThat(evaluator.evaluate(ctx("ceo.kr", "KR", Set.of("EMPLOYEE"), true),
            "APPROVAL_DOC", "APPROVE", attrs).allowed()).isTrue();
    }

    @Test
    void 대외비는_사내망과_인가된_열람자만() {
        Map<String, Object> attrs = Map.of("company_code", "KR", "security_level", "CONFIDENTIAL",
            "authorized_user_ids", List.of("viewer"));
        assertThat(evaluator.evaluate(ctx("viewer", "KR", Set.of("EMPLOYEE"), false), "APPROVAL_DOC", "READ", attrs).reasonCode())
            .isEqualTo("ABAC_CONFIDENTIAL_ENV_DENY");
        assertThat(evaluator.evaluate(ctx("other", "KR", Set.of("EMPLOYEE"), true), "APPROVAL_DOC", "READ", attrs).reasonCode())
            .isEqualTo("ABAC_CONFIDENTIAL_ACL_DENY");
        assertThat(evaluator.evaluate(ctx("viewer", "KR", Set.of("EMPLOYEE"), true), "APPROVAL_DOC", "READ", attrs).allowed()).isTrue();
    }

    @Test
    void 사전검사는_법인격리와_RBAC만_판정하고_리소스_ABAC는_건너뛴다() {
        AuthContext external = ctx("u", "KR", Set.of("EMPLOYEE"), false);
        Map<String, Object> pre = Map.of("company_code", "KR", PolicyEvaluator.PRECHECK_ATTR, true);
        // 보안등급을 모르는 사전 검사에서 사외망 다운로드를 일괄 차단하지 않는다 (서비스가 실제 등급으로 재판정)
        assertThat(evaluator.evaluate(external, "APPROVAL_DOC", "DOWNLOAD", pre).allowed()).isTrue();
        // 사전 검사여도 법인 격리·관리자 RBAC는 그대로 적용된다
        assertThat(evaluator.evaluate(external, "BOARD_MASTER", "ADMIN_MANAGE", pre).reasonCode()).isEqualTo("RBAC_ADMIN_REQUIRED");
        assertThat(evaluator.evaluate(external, "APPROVAL_DOC", "READ",
            Map.of("company_code", "VN", PolicyEvaluator.PRECHECK_ATTR, true)).reasonCode()).isEqualTo("TENANT_ISOLATION_DENY");
    }

    @Test
    void 사외망에서는_내부문서_다운로드가_차단된다() {
        Map<String, Object> attrs = Map.of("company_code", "KR", "security_level", "INTERNAL");
        assertThat(evaluator.evaluate(ctx("u", "KR", Set.of("EMPLOYEE"), false), "APPROVAL_DOC", "DOWNLOAD", attrs).reasonCode())
            .isEqualTo("ABAC_EXTERNAL_DOWNLOAD_DENY");
    }
}
