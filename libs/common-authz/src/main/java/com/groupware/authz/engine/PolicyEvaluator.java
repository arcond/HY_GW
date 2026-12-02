package com.groupware.authz.engine;

import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import java.util.Map;

/**
 * [하이브리드 내장형 -> 중앙 권한 서버(OPA/SpiceDB) 확장 추상화]
 * 향후 OPA 도입 시 이 인터페이스의 구현체만 교체하면 모든 도메인 서비스가 즉시 전환됩니다.
 */
public interface PolicyEvaluator {
    AuthzDecision evaluate(AuthContext context, String resourceType, String action, Map<String, Object> resourceAttrs);
}
