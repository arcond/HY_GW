package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.SecurityLevels;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * [전자결재 S01] 부재·대결 설정 (approval_agencies)
 * - 위임자는 항상 로그인 사용자(ctx.userId). 요청 본문으로 남의 위임을 만들 수 없다.
 * - 대결자는 같은 법인 재직자, 본인 불가. 기간은 최대 90일. 범위(scope)는 대결로 처리할 수 있는 최대 보안등급.
 * - 실제 대결 처리 판정은 ApprovalController.hasValidAgency 가 DB 값으로 한다.
 */
@RestController
@RequestMapping("/bff/v1/approvals/agencies")
public class ApprovalAgencyController {

    static final Duration MAX_PERIOD = Duration.ofDays(90);

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ApprovalLineResolver resolver;

    public ApprovalAgencyController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ApprovalLineResolver resolver) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.resolver = resolver;
    }

    /** 내가 맡긴 위임과 내가 받은 위임 (활성 법인) */
    @GetMapping
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> list(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        return jdbc.queryForList(
            "SELECT g.agency_id, g.granter_user_id, gu.full_name AS granter_name, g.agency_user_id, au.full_name AS agency_name, " +
            "g.agency_scope, g.valid_from_utc, g.valid_to_utc, g.active_yn FROM approval_agencies g " +
            "LEFT JOIN erp_users gu ON gu.user_id = g.granter_user_id LEFT JOIN erp_users au ON au.user_id = g.agency_user_id " +
            "WHERE g.company_code = ? AND (g.granter_user_id = ? OR g.agency_user_id = ?) ORDER BY g.agency_id DESC",
            ctx.activeCompanyCode(), ctx.userId(), ctx.userId());
    }

    @PostMapping
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> create(AuthContext ctx, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        if (!(req.get("agencyUserId") instanceof String rawAgent) || !rawAgent.trim().matches(ApprovalLineResolver.USER_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대결자를 지정하세요.");
        }
        String agent = rawAgent.trim();
        if (agent.equals(ctx.userId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "본인을 대결자로 지정할 수 없습니다.");
        }
        resolver.requireActiveMember(ctx.activeCompanyCode(), agent, "대결자");
        String scope = SecurityLevels.requireValid(req.getOrDefault("scope", "INTERNAL"));
        Instant from = parseTime(req.get("validFrom"), Instant.now());
        Instant to = parseTime(req.get("validTo"), null);
        if (to == null || !to.isAfter(from) || Duration.between(from, to).compareTo(MAX_PERIOD) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대결 기간은 시작 뒤에 끝나야 하고 최대 90일입니다.");
        }
        Long id = jdbc.queryForObject(
            "INSERT INTO approval_agencies (company_code, granter_user_id, agency_user_id, agency_scope, valid_from_utc, valid_to_utc, active_yn) " +
            "VALUES (?, ?, ?, ?, ?, ?, TRUE) RETURNING agency_id",
            Long.class, ctx.activeCompanyCode(), ctx.userId(), agent, scope, Timestamp.from(from), Timestamp.from(to));
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_AGENCY", String.valueOf(id), "CREATE", "ALLOW");
        return Map.of("agencyId", id);
    }

    /** 내가 맡긴 위임만 해제한다 (행은 남기고 비활성화) */
    @DeleteMapping("/{agencyId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> revoke(AuthContext ctx, @PathVariable Long agencyId) {
        rlsAudit.applyRls(ctx);
        int n = jdbc.update("UPDATE approval_agencies SET active_yn = FALSE WHERE agency_id = ? AND company_code = ? AND granter_user_id = ?",
            agencyId, ctx.activeCompanyCode(), ctx.userId());
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "대결 설정을 찾을 수 없습니다.");
        }
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_AGENCY", String.valueOf(agencyId), "REVOKE", "ALLOW");
        return Map.of("agencyId", agencyId, "active", false);
    }

    private static Instant parseTime(Object raw, Instant fallback) {
        if (raw == null) return fallback;
        try {
            return OffsetDateTime.parse(String.valueOf(raw)).toInstant();
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시각 형식이 올바르지 않습니다 (ISO-8601, 예: 2026-12-10T09:00:00+09:00).");
        }
    }
}
