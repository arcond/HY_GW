package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * [전자결재 S01] 공문 수신 접수 (approval_receipts)
 * - 수신 부서의 현재 부서원(서버가 계산한 활성 부서)만 담당자를 지정하고, 담당자만 처리 완료한다.
 * - 담당자도 그 부서의 재직자여야 한다. 목록은 문서함 box=RECEIVED.
 */
@RestController
@RequestMapping("/bff/v1/approvals/receipts/{receiptId}")
public class ApprovalReceiptController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;

    public ApprovalReceiptController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
    }

    /** 접수·담당자 지정: RECEIVED/ASSIGNED → ASSIGNED */
    @PostMapping("/assign")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> assign(AuthContext ctx, @PathVariable Long receiptId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> r = lockMyDeptReceipt(ctx, receiptId);
        if (!List.of("RECEIVED", "ASSIGNED").contains(String.valueOf(r.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "접수할 수 있는 상태가 아닙니다.");
        }
        String assignee = req.get("assigneeUserId") instanceof String s ? s.trim() : "";
        Integer member = jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.dept_id = ? AND a.user_id = ? AND u.account_status = 'ACTIVE' " +
            "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW())",
            Integer.class, ctx.activeCompanyCode(), r.get("receiver_dept_id"), assignee);
        if (member == null || member == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "담당자는 수신 부서의 재직자여야 합니다.");
        }
        jdbc.update("UPDATE approval_receipts SET status = 'ASSIGNED', assignee_user_id = ?, status_changed_at = now() WHERE receipt_id = ?",
            assignee, receiptId);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_RECEIPT", String.valueOf(receiptId), "ASSIGN", "ALLOW");
        return Map.of("receiptId", receiptId, "status", "ASSIGNED", "assigneeUserId", assignee);
    }

    /** 처리 완료: 담당자 본인만, ASSIGNED → DONE */
    @PostMapping("/complete")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> complete(AuthContext ctx, @PathVariable Long receiptId) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> r = lockMyDeptReceipt(ctx, receiptId);
        if (!"ASSIGNED".equals(r.get("status")) || !ctx.userId().equals(r.get("assignee_user_id"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "담당자로 지정된 공문만 처리 완료할 수 있습니다.");
        }
        jdbc.update("UPDATE approval_receipts SET status = 'DONE', status_changed_at = now() WHERE receipt_id = ?", receiptId);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_RECEIPT", String.valueOf(receiptId), "COMPLETE", "ALLOW");
        return Map.of("receiptId", receiptId, "status", "DONE");
    }

    /** 내 활성 부서가 수신처인 수신 행만 (남의 부서·다른 법인·미수신은 404) */
    private Map<String, Object> lockMyDeptReceipt(AuthContext ctx, Long receiptId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT receipt_id, receiver_dept_id, status, assignee_user_id FROM approval_receipts " +
            "WHERE receipt_id = ? AND company_code = ? AND receiver_dept_id = ? AND status <> 'WAITING' AND status <> 'CANCELLED' FOR UPDATE",
            receiptId, ctx.activeCompanyCode(), ctx.activeDeptId());
        if (ctx.activeDeptId() == null || rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "수신 공문을 찾을 수 없습니다.");
        }
        return rows.get(0);
    }
}
