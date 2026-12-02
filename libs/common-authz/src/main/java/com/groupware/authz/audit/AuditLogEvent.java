package com.groupware.authz.audit;

import java.time.Instant;
import java.util.Map;

/** UTC 표준화 중앙 감사 로그 이벤트 (ELK/OpenSearch 연동 포맷) */
public record AuditLogEvent(
    Instant occurredUtc,
    String traceId,
    String actorUserId,
    String companyCode,
    String sourceIp,
    String edgeRegion,
    String serviceName,
    String resourceType,
    String resourceId,
    String actionCode,
    String decision,
    String reasonCode,
    Map<String, Object> metadata
) {}
