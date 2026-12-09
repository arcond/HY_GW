package com.groupware.runtime.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.runtime.board.AttachmentStorage;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.util.*;

/**
 * [전자결재 S01] 문서 이력·재기안·회수
 * - 이력: 문서 열람 판정(ApprovalController.downloadDecision — 관여자 + 보안등급)을 통과한 사람만
 * - 재기안: 기안자 본인, 반려·완료 문서 → 새 임시 저장 문서 (원문서는 그대로, origin_doc_id 로 연결)
 * - 회수: 기안자 본인, 1단계가 아직 아무도 처리하지 않았을 때만 → 임시 저장으로 되돌림
 */
@RestController
@RequestMapping("/bff/v1/approvals/documents/{docId}")
public class ApprovalDocumentActionsController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final ObjectMapper objectMapper;
    private final AttachmentStorage storage;

    public ApprovalDocumentActionsController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer,
                                             ObjectMapper objectMapper, AttachmentStorage storage) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.objectMapper = objectMapper;
        this.storage = storage;
    }

    /** 문서 이력 (상신·결재·반려·전결·대결·후결·회수·재기안). 관여자가 아니거나 대외비 조건 밖이면 403 */
    @GetMapping("/history")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public List<Map<String, Object>> history(AuthContext ctx, @PathVariable Long docId) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> doc = loadDoc(ctx, docId, false);
        AuthzDecision decision = ApprovalController.downloadDecision(jdbc, authorizer, ctx, doc, docId);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
        return jdbc.queryForList(
            "SELECT h.history_id, h.action_type, h.actor_user_id, u.full_name AS actor_name, h.step_order, " +
            "h.from_status, h.to_status, h.comments, h.occurred_at_utc FROM approval_histories h " +
            "LEFT JOIN erp_users u ON u.user_id = h.actor_user_id WHERE h.doc_id = ? ORDER BY h.history_id", docId);
    }

    /** 재기안: 내용·저장 시점 양식 정의·결재선 초안·첨부를 복사한 새 임시 저장 문서 */
    @PostMapping("/redraft")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> redraft(AuthContext ctx, @PathVariable Long docId) throws Exception {
        rlsAudit.applyRls(ctx);
        Map<String, Object> doc = loadDoc(ctx, docId, true);
        String status = String.valueOf(doc.get("status"));
        if (!"APPROVED".equals(status) && !"REJECTED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "반려되었거나 완료된 문서만 재기안할 수 있습니다.");
        }
        Integer formOk = jdbc.queryForObject(
            "SELECT COUNT(*) FROM approval_form_templates WHERE form_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?)",
            Integer.class, doc.get("form_id"), ctx.activeCompanyCode());
        if (formOk == null || formOk == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 양식은 더 이상 사용할 수 없어 재기안할 수 없습니다.");
        }
        Map<String, Object> payload = draftPayload(docId, String.valueOf(doc.get("payload_json")));
        Long newId = jdbc.queryForObject(
            "INSERT INTO approval_documents (doc_no, company_code, dept_id, form_id, drafter_user_id, title, payload_json, security_level, " +
            "status, is_urgent, doc_kind, origin_doc_id, is_public, retention_years) VALUES (NULL, ?, ?, ?, ?, ?, ?::jsonb, ?, 'DRAFT', ?, ?, ?, ?, ?) RETURNING doc_id",
            Long.class, ctx.activeCompanyCode(), ctx.activeDeptId(), doc.get("form_id"), ctx.userId(), doc.get("title"),
            // 문서정보(공개여부·보존연한)도 원문서 값을 그대로 이어받는다
            objectMapper.writeValueAsString(payload), doc.get("security_level"), doc.get("is_urgent"), doc.get("doc_kind"), docId,
            doc.get("is_public"), doc.get("retention_years"));
        copyAttachments(ctx, docId, newId);
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) " +
            "VALUES (?, ?, ?, 'REDRAFT', 0, ?, ?, ?)",
            docId, ctx.activeCompanyCode(), ctx.userId(), status, status, "재기안 문서 #" + newId);
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(newId), "REDRAFT", "ALLOW");
        return Map.of("docId", newId, "status", "DRAFT", "originDocId", docId);
    }

    /** 회수: 진행 중이고 1단계에서 아무도 처리하지 않았을 때만. 결재선은 지우고 초안으로 보존한다 */
    @PostMapping("/withdraw")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> withdraw(AuthContext ctx, @PathVariable Long docId) throws Exception {
        rlsAudit.applyRls(ctx);
        Map<String, Object> doc = loadDoc(ctx, docId, true);
        Integer decided = jdbc.queryForObject(
            "SELECT COUNT(*) FROM approval_line_steps WHERE doc_id = ? AND step_type IN ('APPROVAL','AGREEMENT') AND decision_status <> 'PENDING'",
            Integer.class, docId);
        if (!"IN_PROGRESS".equals(doc.get("status")) || ((Number) doc.get("current_step_order")).intValue() != 1
            || (decided != null && decided > 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "결재가 시작되기 전(1단계 미처리)인 진행 문서만 회수할 수 있습니다.");
        }
        Map<String, Object> payload = draftPayload(docId, String.valueOf(doc.get("payload_json")));
        // 처리되지 않은 결재선 행만 지울 수 있다 (DB 정책이 한 번 더 막는다)
        jdbc.update("DELETE FROM approval_line_steps WHERE doc_id = ?", docId);
        Integer left = jdbc.queryForObject("SELECT COUNT(*) FROM approval_line_steps WHERE doc_id = ?", Integer.class, docId);
        if (left != null && left > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 결재선이 있어 회수할 수 없습니다.");
        }
        jdbc.update("UPDATE approval_receipts SET status = 'CANCELLED', status_changed_at = now() WHERE doc_id = ?", docId);
        jdbc.update(
            "UPDATE approval_documents SET status = 'DRAFT', doc_no = NULL, current_step_order = 1, due_at = NULL, status_changed_at = now(), " +
            "payload_json = ?::jsonb WHERE doc_id = ? AND status = 'IN_PROGRESS'",
            objectMapper.writeValueAsString(payload), docId);
        jdbc.update(
            "INSERT INTO approval_histories (doc_id, company_code, actor_user_id, action_type, step_order, from_status, to_status, comments) " +
            "VALUES (?, ?, ?, 'WITHDRAW', 0, 'IN_PROGRESS', 'DRAFT', '기안자 회수')",
            docId, ctx.activeCompanyCode(), ctx.userId());
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_DOC", String.valueOf(docId), "WITHDRAW", "ALLOW");
        return Map.of("docId", docId, "status", "DRAFT");
    }

    /**
     * 활성 법인의 문서를 읽는다. ownOnly 이면 기안자 본인 문서만(아니면 404) + 행 잠금.
     * 관여 판정은 호출자가 한다.
     */
    private Map<String, Object> loadDoc(AuthContext ctx, Long docId, boolean ownOnly) {
        List<Map<String, Object>> docs = jdbc.queryForList(
            "SELECT doc_id, company_code, dept_id, form_id, drafter_user_id, title, payload_json::text AS payload_json, security_level, " +
            "status, is_urgent, doc_kind, is_public, retention_years, current_step_order FROM approval_documents WHERE doc_id = ? AND company_code = ?" +
            (ownOnly ? " AND drafter_user_id = ? FOR UPDATE" : ""),
            ownOnly ? new Object[]{docId, ctx.activeCompanyCode(), ctx.userId()} : new Object[]{docId, ctx.activeCompanyCode()});
        if (docs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "결재 문서를 찾을 수 없습니다.");
        }
        return docs.get(0);
    }

    /** 상신된 문서의 결재선을 임시 저장 초안(draftLine, 편집 결재선 형식)으로 되돌린 payload */
    private Map<String, Object> draftPayload(Long docId, String payloadJson) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>(objectMapper.readValue(payloadJson, new TypeReference<Map<String, Object>>() {}));
        List<Map<String, Object>> steps = jdbc.queryForList(
            "SELECT step_order, approver_user_id, step_type, target_dept_id FROM approval_line_steps WHERE doc_id = ? ORDER BY step_order, step_id", docId);
        List<Map<String, String>> line = new ArrayList<>();
        List<String> refs = new ArrayList<>(), viewers = new ArrayList<>(), deptRefs = new ArrayList<>(), posts = new ArrayList<>();
        Map<Integer, Integer> perOrder = new HashMap<>();
        for (Map<String, Object> s : steps) {
            String type = String.valueOf(s.get("step_type"));
            String user = s.get("approver_user_id") == null ? null : String.valueOf(s.get("approver_user_id"));
            switch (type) {
                case "APPROVAL", "AGREEMENT" -> {
                    line.add(Map.of("type", type, "userId", user));
                    perOrder.merge(((Number) s.get("step_order")).intValue(), 1, Integer::sum);
                }
                case "POST_APPROVAL" -> posts.add(user);
                case "REFERENCE" -> refs.add(user);
                case "VIEWER" -> viewers.add(user);
                case "DEPT_REFERENCE" -> deptRefs.add(String.valueOf(s.get("target_dept_id")));
                default -> { }
            }
        }
        posts.forEach(u -> line.add(Map.of("type", "POST_APPROVAL", "userId", u)));
        Map<String, Object> draftLine = new LinkedHashMap<>();
        draftLine.put("line", line);
        // 같은 순서에 두 줄 이상이면 병렬 합의였다
        draftLine.put("agreementMode", perOrder.values().stream().anyMatch(n -> n > 1) ? "PARALLEL" : "SEQUENTIAL");
        draftLine.put("referenceUserIds", refs);
        draftLine.put("viewerUserIds", viewers);
        draftLine.put("deptReferenceIds", deptRefs);
        draftLine.put("receiverDeptIds", jdbc.queryForList(
            "SELECT receiver_dept_id FROM approval_receipts WHERE doc_id = ? AND status <> 'CANCELLED' ORDER BY receipt_id", String.class, docId));
        payload.remove("opinion");
        payload.put("draftLine", draftLine);
        return payload;
    }

    /** 첨부를 새 저장 키로 복사한다 (원문서 파일과 독립). 롤백되면 복사한 파일을 지운다 */
    private void copyAttachments(AuthContext ctx, Long fromDocId, Long toDocId) throws Exception {
        List<Map<String, Object>> files = jdbc.queryForList(
            "SELECT original_name, stored_key, content_type, file_size_bytes FROM approval_attachments WHERE doc_id = ? ORDER BY file_id", fromDocId);
        for (Map<String, Object> f : files) {
            String oldKey = String.valueOf(f.get("stored_key"));
            java.nio.file.Path source = storage.resolve(oldKey);
            if (!Files.exists(source)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "원문서의 첨부파일을 찾을 수 없어 재기안할 수 없습니다.");
            }
            String ext = oldKey.substring(oldKey.lastIndexOf('.') + 1);
            String newKey = storage.store(ctx.activeCompanyCode(), ext, Files.readAllBytes(source));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) storage.deleteQuietly(newKey);
                }
            });
            jdbc.update(
                "INSERT INTO approval_attachments (doc_id, company_code, original_name, stored_key, content_type, file_size_bytes, uploaded_by) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                toDocId, ctx.activeCompanyCode(), f.get("original_name"), newKey, f.get("content_type"), f.get("file_size_bytes"), ctx.userId());
        }
    }
}
