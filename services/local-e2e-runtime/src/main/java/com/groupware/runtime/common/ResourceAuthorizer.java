package com.groupware.runtime.common;

import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * [리소스 단위 권한 재판정]
 * AOP 사전 검사는 법인 격리·관리자 RBAC만 보므로, 리소스를 조회한 뒤 이 클래스로 정책을 다시 판정한다.
 * - 보안 의도: 판정 속성은 반드시 DB에서 조회한 값으로 채운다. 요청 본문 값을 넣으면 등급·결재자를 위조할 수 있다.
 */
@Component
public class ResourceAuthorizer {

    private final PolicyEvaluator policyEvaluator;

    public ResourceAuthorizer(PolicyEvaluator policyEvaluator) {
        this.policyEvaluator = policyEvaluator;
    }

    /** 판정 결과만 돌려준다 (거부 기록 등 호출 측 후처리가 필요한 경우). */
    public AuthzDecision evaluate(AuthContext ctx, String resourceType, String action, Map<String, Object> attrs) {
        return policyEvaluator.evaluate(ctx, resourceType, action, attrs);
    }

    /** 거부면 403으로 즉시 중단한다. */
    public void require(AuthContext ctx, String resourceType, String action, Map<String, Object> attrs) {
        AuthzDecision decision = evaluate(ctx, resourceType, action, attrs);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
    }
}
