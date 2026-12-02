package com.groupware.authz.engine;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import java.util.Map;

/**
 * [하이브리드 내장형 -> 중앙 권한 서버(OPA/SpiceDB) 확장 추상화]
 * 향후 OPA 도입 시 이 인터페이스의 구현체만 교체하면 모든 도메인 서비스가 즉시 전환됩니다.
 */
public interface PolicyEvaluator {
    /**
     * AOP 사전 검사 표시 속성. true 이면 법인 격리·관리자 RBAC까지만 판정하고
     * 리소스 단위 ABAC(보안등급·사내망·열람자·결재자)는 건너뛴다.
     * 보안 의도: 사전 검사는 리소스를 조회하기 전이라 보안등급을 모른다. 리소스 판정은 서비스가 DB 값으로 반드시 다시 호출한다.
     * 이 속성은 GroupwareAuthzAspect만 넣는다 (요청 본문 값은 판정 속성에 섞지 않는다).
     */
    String PRECHECK_ATTR = "__precheck";

    AuthzDecision evaluate(AuthContext context, String resourceType, String action, Map<String, Object> resourceAttrs);
}
