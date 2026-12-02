package com.groupware.authz.aop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.audit.AuditLogEvent;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Aspect
@Component
public class GroupwareAuthzAspect {

    private static final Logger AUDIT_LOGGER = LoggerFactory.getLogger("CENTRAL_AUDIT_LOG");
    private final PolicyEvaluator policyEvaluator;
    private final ObjectMapper objectMapper;

    @Value("${spring.application.name:unknown-service}")
    private String serviceName;

    public GroupwareAuthzAspect(PolicyEvaluator policyEvaluator, ObjectMapper objectMapper) {
        this.policyEvaluator = policyEvaluator;
        this.objectMapper = objectMapper;
    }

    @Around("@annotation(authz)")
    public Object verifyAndAudit(ProceedingJoinPoint joinPoint, RequireGroupwareAuthz authz) throws Throwable {
        AuthContext ctx = null;
        for (Object arg : joinPoint.getArgs()) {
            if (arg instanceof AuthContext c) ctx = c;
        }
        // 요청 본문(Map 등) 값은 권한 판정 속성에 절대 섞지 않는다.
        // 여기서는 "활성 법인 + 행위" 수준의 사전 검사만 하고, 리소스 단위 ABAC(보안등급/결재선/열람자)는
        // 각 서비스가 DB에서 리소스를 조회한 뒤 PolicyEvaluator로 다시 판정한다.
        Map<String, Object> attrs = new HashMap<>();
        if (ctx != null) attrs.put("company_code", ctx.activeCompanyCode());

        AuthzDecision decision = policyEvaluator.evaluate(ctx, authz.resource(), authz.action(), attrs);
        emitAudit(ctx, authz, decision, attrs);

        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
        return joinPoint.proceed();
    }

    private void emitAudit(AuthContext ctx, RequireGroupwareAuthz authz, AuthzDecision decision, Map<String, Object> attrs) {
        try {
            AuditLogEvent event = new AuditLogEvent(
                Instant.now(),
                ctx != null ? ctx.traceId() : "NO-TRACE",
                ctx != null ? ctx.userId() : "ANONYMOUS",
                ctx != null ? ctx.activeCompanyCode() : "UNKNOWN",
                ctx != null ? ctx.sourceIp() : "0.0.0.0",
                ctx != null ? ctx.edgeRegion() : "UNKNOWN",
                serviceName,
                authz.resource(),
                String.valueOf(attrs.getOrDefault("resource_id", "-")),
                authz.action(),
                decision.allowed() ? "ALLOW" : "DENY",
                decision.reasonCode(),
                attrs
            );
            AUDIT_LOGGER.info(objectMapper.writeValueAsString(event));
        } catch (Exception ignored) {}
    }
}
