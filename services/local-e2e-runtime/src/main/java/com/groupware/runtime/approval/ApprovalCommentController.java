package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * [전자결재] 문서 댓글 (infra/db/17_approval_comments.sql)
 * - 상신된 문서만. 읽기·쓰기 모두 첨부 다운로드와 같은 판정(기안자·결재선·참조·승인 뒤 열람자, 대외비 조건).
 * - 지우기는 작성자 본인만.
 */
@RestController
@RequestMapping("/bff/v1")
public class ApprovalCommentController {

    private static final int MAX_LENGTH = 2000;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;

    public ApprovalCommentController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
    }

    @GetMapping("/approvals/documents/{docId}/comments")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> list(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        requireParticipant(ctx, docId);
        return comments(ctx, docId);
    }

    @PostMapping("/approvals/documents/{docId}/comments")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> add(AuthContext ctx, @PathVariable Long docId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> doc = requireParticipant(ctx, docId);
        String body = req.get("body") instanceof String s ? s.strip() : "";
        if (body.isEmpty() || body.length() > MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "댓글은 1~" + MAX_LENGTH + "자여야 합니다.");
        }
        jdbc.update("INSERT INTO approval_comments (doc_id, company_code, author_user_id, body) VALUES (?, ?, ?, ?)",
            docId, doc.get("company_code"), ctx.userId(), body);
        return comments(ctx, docId);
    }

    @DeleteMapping("/approvals/comments/{commentId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public Map<String, Object> delete(AuthContext ctx, @PathVariable Long commentId) {
        rlsAudit.applyRls(ctx);
        int n = jdbc.update("DELETE FROM approval_comments WHERE comment_id = ? AND author_user_id = ? AND company_code = ?",
            commentId, ctx.userId(), ctx.activeCompanyCode());
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "지울 수 있는 댓글이 없습니다.");
        }
        return Map.of("deleted", commentId);
    }

    /** 활성 법인의 상신된 문서 + 문서 관여자(또는 시스템 관리자). 아니면 404/403 */
    private Map<String, Object> requireParticipant(AuthContext ctx, long docId) {
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT doc_id, company_code, dept_id, security_level, status, drafter_user_id FROM approval_documents " +
            "WHERE doc_id = ? AND company_code = ? AND status NOT IN ('DRAFT','DISCARDED')",
            docId, ctx.activeCompanyCode());
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        AuthzDecision decision = ApprovalController.downloadDecision(jdbc, authorizer, ctx, docs.get(0), docId);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
        return docs.get(0);
    }

    private List<Map<String, Object>> comments(AuthContext ctx, long docId) {
        return jdbc.queryForList(
            "SELECT c.comment_id, c.author_user_id, COALESCE(u.full_name, c.author_user_id) AS author_name, u.position_title AS author_title, " +
            "c.body, c.created_at_utc, (c.author_user_id = ?) AS mine " +
            "FROM approval_comments c LEFT JOIN erp_users u ON u.user_id = c.author_user_id WHERE c.doc_id = ? ORDER BY c.comment_id",
            ctx.userId(), docId);
    }
}
