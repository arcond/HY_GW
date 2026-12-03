package com.groupware.runtime.board;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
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
 * [게시판 첨부파일] 업로드 · 다운로드
 * 보안 의도:
 * - 업로드는 게시글 작성자만, 첨부를 허용한 게시판에서만 가능하다. 보안등급은 요청 값이 아니라 게시글 등급을 따른다
 *   (첨부만 PUBLIC으로 낮춰 사외망에서 내려받는 우회 차단).
 * - 다운로드는 게시판 가시성(법인 + read_roles)을 먼저 확인하고(아니면 404),
 *   DB에 저장된 법인·보안등급으로 정책을 다시 판정한다 (사외망 INTERNAL/CONFIDENTIAL 차단, 대외비 정규직+사내망).
 * - 허용·거부 모두 central_audit_logs 에 남긴다. 응답은 항상 attachment + no-store 이다.
 */
@RestController
@RequestMapping("/bff/v1/boards")
public class BoardAttachmentController {

    /** 게시글당 첨부 개수 상한 (저장소 남용 방지) */
    static final int MAX_ATTACHMENTS_PER_POST = 10;

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final BoardAccess access;
    private final AttachmentStorage storage;

    public BoardAttachmentController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer,
                                     BoardAccess access, AttachmentStorage storage) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.access = access;
        this.storage = storage;
    }

    @PostMapping(path = "/posts/{postId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> upload(AuthContext ctx, @PathVariable Long postId, @RequestParam("file") MultipartFile file) throws Exception {
        rlsAudit.applyRls(ctx);
        Map<String, Object> post = access.requireVisiblePost(ctx, postId);
        if (!Boolean.TRUE.equals(post.get("allow_attachment"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 게시판은 첨부파일을 허용하지 않습니다.");
        }
        if (!ctx.userId().equals(String.valueOf(post.get("author_user_id")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "첨부파일은 게시글 작성자만 올릴 수 있습니다.");
        }
        String company = String.valueOf(post.get("company_code"));
        // 전사 공통(ALL) 게시글 첨부는 SYSTEM_ADMIN만 (정책 엔진의 ALL 쓰기 규칙)
        authorizer.require(ctx, "BOARD_POST", "CREATE", Map.of("company_code", company));

        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM board_attachments WHERE post_id = ?", Integer.class, postId);
        if (count != null && count >= MAX_ATTACHMENTS_PER_POST) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "게시글당 첨부파일은 " + MAX_ATTACHMENTS_PER_POST + "개까지입니다.");
        }

        if (file.getSize() > AttachmentValidator.MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "첨부파일은 20MB 이하만 업로드할 수 있습니다.");
        }
        byte[] content = file.getBytes();
        AttachmentValidator.Validated v = AttachmentValidator.validate(file.getOriginalFilename(), content);
        String securityLevel = String.valueOf(post.get("security_level"));

        String key = storage.store(company, v.extension(), content);
        // DB 저장이 실패해 롤백되면 방금 쓴 파일을 지운다
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) storage.deleteQuietly(key);
            }
        });

        Long fileId = jdbc.queryForObject(
            "INSERT INTO board_attachments (post_id, company_code, original_name, stored_key, content_type, file_size_bytes, security_level, uploaded_by) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING file_id",
            Long.class, postId, company, v.originalName(), key, v.contentType(), (long) content.length, securityLevel, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_ATTACHMENT", String.valueOf(fileId), "CREATE", "ALLOW");
        return Map.of("fileId", fileId, "originalName", v.originalName(), "fileSizeBytes", content.length, "securityLevel", securityLevel);
    }

    @GetMapping("/attachments/{fileId}")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "DOWNLOAD")
    public ResponseEntity<Resource> download(AuthContext ctx, @PathVariable Long fileId) {
        rlsAudit.applyRls(ctx);
        // 게시판 가시성(소유·ALL·공유 법인 + read_roles)을 만족하는 첨부만 조회. 아니면 존재 여부도 알리지 않는다.
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT a.file_id, a.company_code, a.original_name, a.stored_key, a.content_type, a.security_level " +
            "FROM board_attachments a " +
            "JOIN board_posts p ON p.post_id = a.post_id " +
            "JOIN board_masters m ON m.board_id = p.board_id AND m.active_yn = TRUE " +
            "WHERE a.file_id = ? AND p.deleted_at_utc IS NULL AND " + BoardAccess.BOARD_VISIBLE_M + " " +
            "AND (m.read_roles && string_to_array(?, ',') OR ?)",
            fileId, ctx.activeCompanyCode(), BoardAccess.roleCsv(ctx), BoardAccess.isSystemAdmin(ctx)
        );
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "첨부파일을 찾을 수 없습니다.");
        }
        Map<String, Object> a = rows.get(0);
        // 공유 게시판의 타 법인 작성 첨부도 위 조회(소유·공유 가시성)로 이미 검증됐다. 정책 엔진의 법인 격리 판정이
        // 공유 첨부를 막지 않도록, ALL 이 아니면 DB 가시성을 통과한 활성 법인 기준으로 판정한다(보안등급 ABAC는 그대로 적용).
        String policyCompany = "ALL".equals(String.valueOf(a.get("company_code"))) ? "ALL" : ctx.activeCompanyCode();

        // 게시판 대외비의 열람자 범위 = 게시판 read_roles (위 조회에서 이미 확인). 그래서 요청자를 열람자로 넘기고,
        // 정책 엔진은 정규직 + 사내망 조건과 사외망 다운로드 차단을 판정한다 (게시글 본문 마스킹 규칙과 동일).
        AuthzDecision decision = authorizer.evaluate(ctx, "BOARD_POST", "DOWNLOAD", Map.of(
            "company_code", policyCompany,
            "security_level", String.valueOf(a.get("security_level")),
            "authorized_user_ids", List.of(ctx.userId()),
            "resource_id", String.valueOf(fileId)
        ));
        if (!decision.allowed()) {
            rlsAudit.recordAuditIndependently(ctx, "board-service", "BOARD_ATTACHMENT", String.valueOf(fileId), "DOWNLOAD", "DENY", decision.reasonCode());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }

        Path path = storage.resolve(String.valueOf(a.get("stored_key")));
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "저장소에서 첨부파일을 찾을 수 없습니다.");
        }
        rlsAudit.recordAuditIndependently(ctx, "board-service", "BOARD_ATTACHMENT", String.valueOf(fileId), "DOWNLOAD", "ALLOW");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(String.valueOf(a.get("content_type"))));
        headers.setContentDisposition(ContentDisposition.attachment()
            .filename(String.valueOf(a.get("original_name")), StandardCharsets.UTF_8).build());
        // 인증된 응답이므로 공유 캐시(CDN/Edge)에 남기지 않는다
        headers.setCacheControl(CacheControl.noStore().mustRevalidate());
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(new FileSystemResource(path), headers, HttpStatus.OK);
    }
}
