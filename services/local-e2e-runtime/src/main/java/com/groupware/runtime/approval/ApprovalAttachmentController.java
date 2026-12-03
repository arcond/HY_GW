package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.runtime.board.AttachmentStorage;
import com.groupware.runtime.board.AttachmentValidator;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * [전자결재 첨부파일] 업로드 · 삭제 · 다운로드
 * 보안 의도:
 * - 올리기·지우기는 기안자 본인이 임시 저장(DRAFT) 문서에만 한다. 상신 뒤 첨부는 결재 대상이므로 바꿀 수 없다.
 * - 내려받기는 PDF 출력과 같은 판정(문서 관여자 또는 시스템 관리자 + 문서 보안등급 ABAC)을 쓴다.
 * - 파일 검증·저장은 게시판 첨부와 같은 검증기·저장소(UUID 키)를 쓴다. 허용·거부 모두 감사로그에 남긴다.
 */
@RestController
@RequestMapping("/bff/v1/approvals")
public class ApprovalAttachmentController {

    /** 문서당 첨부 개수 상한 (저장소 남용 방지) */
    static final int MAX_ATTACHMENTS_PER_DOC = 10;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final AttachmentStorage storage;

    public ApprovalAttachmentController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer,
                                        AttachmentStorage storage) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.storage = storage;
    }

    @PostMapping(path = "/documents/{docId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> upload(AuthContext ctx, @PathVariable Long docId, @RequestParam("file") MultipartFile file) throws Exception {
        rlsAudit.applyRls(ctx);
        requireOwnDraft(ctx, docId);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM approval_attachments WHERE doc_id = ?", Integer.class, docId);
        if (count != null && count >= MAX_ATTACHMENTS_PER_DOC) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "문서당 첨부파일은 " + MAX_ATTACHMENTS_PER_DOC + "개까지입니다.");
        }
        if (file.getSize() > AttachmentValidator.MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "첨부파일은 20MB 이하만 업로드할 수 있습니다.");
        }
        byte[] content = file.getBytes();
        AttachmentValidator.Validated v = AttachmentValidator.validate(file.getOriginalFilename(), content);

        String key = storage.store(ctx.activeCompanyCode(), v.extension(), content);
        // DB 저장이 실패해 롤백되면 방금 쓴 파일을 지운다
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) storage.deleteQuietly(key);
            }
        });
        Long fileId = jdbc.queryForObject(
            "INSERT INTO approval_attachments (doc_id, company_code, original_name, stored_key, content_type, file_size_bytes, uploaded_by) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING file_id",
            Long.class, docId, ctx.activeCompanyCode(), v.originalName(), key, v.contentType(), (long) content.length, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_ATTACHMENT", String.valueOf(fileId), "CREATE", "ALLOW");
        return Map.of("fileId", fileId, "originalName", v.originalName(), "fileSizeBytes", content.length);
    }

    @DeleteMapping("/attachments/{fileId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> delete(AuthContext ctx, @PathVariable Long fileId) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT doc_id, stored_key FROM approval_attachments WHERE file_id = ? AND company_code = ?", fileId, ctx.activeCompanyCode());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "첨부파일을 찾을 수 없습니다.");
        }
        requireOwnDraft(ctx, ((Number) rows.get(0).get("doc_id")).longValue());
        jdbc.update("DELETE FROM approval_attachments WHERE file_id = ?", fileId);
        String key = String.valueOf(rows.get(0).get("stored_key"));
        // 커밋된 뒤에만 파일을 지운다 (롤백되면 행이 남으므로 파일도 남긴다)
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.deleteQuietly(key);
            }
        });
        rlsAudit.recordAudit(ctx, "approval-service", "APPROVAL_ATTACHMENT", String.valueOf(fileId), "DELETE", "ALLOW");
        return Map.of("fileId", fileId, "deleted", true);
    }

    @GetMapping("/attachments/{fileId}")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "DOWNLOAD")
    public ResponseEntity<Resource> download(AuthContext ctx, @PathVariable Long fileId) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT a.doc_id, a.original_name, a.stored_key, a.content_type, d.company_code, d.dept_id, d.security_level, d.status, d.drafter_user_id " +
            "FROM approval_attachments a JOIN approval_documents d ON d.doc_id = a.doc_id " +
            "WHERE a.file_id = ? AND d.company_code = ? AND d.status <> 'DISCARDED'",
            fileId, ctx.activeCompanyCode()
        );
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "첨부파일을 찾을 수 없습니다.");
        }
        Map<String, Object> a = rows.get(0);
        AuthzDecision decision = ApprovalController.downloadDecision(jdbc, authorizer, ctx, a, ((Number) a.get("doc_id")).longValue());
        if (!decision.allowed()) {
            rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_ATTACHMENT", String.valueOf(fileId), "DOWNLOAD", "DENY", decision.reasonCode());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
        Path path = storage.resolve(String.valueOf(a.get("stored_key")));
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "저장소에서 첨부파일을 찾을 수 없습니다.");
        }
        rlsAudit.recordAuditIndependently(ctx, "approval-service", "APPROVAL_ATTACHMENT", String.valueOf(fileId), "DOWNLOAD", "ALLOW");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(String.valueOf(a.get("content_type"))));
        headers.setContentDisposition(ContentDisposition.attachment()
            .filename(String.valueOf(a.get("original_name")), StandardCharsets.UTF_8).build());
        headers.setCacheControl(CacheControl.noStore().mustRevalidate());
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(new FileSystemResource(path), headers, HttpStatus.OK);
    }

    /** 본인 임시 저장 문서인지 확인하고 행을 잠근다: 남의 문서·없는 문서는 404, 상신·삭제된 문서는 409 */
    private void requireOwnDraft(AuthContext ctx, long docId) {
        List<String> status = jdbc.queryForList(
            "SELECT status FROM approval_documents WHERE doc_id = ? AND company_code = ? AND drafter_user_id = ? FOR UPDATE",
            String.class, docId, ctx.activeCompanyCode(), ctx.userId()
        );
        if (status.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "임시 저장 문서를 찾을 수 없습니다.");
        }
        if (!"DRAFT".equals(status.get(0))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "임시 저장 상태인 문서만 첨부를 바꿀 수 있습니다.");
        }
    }
}
