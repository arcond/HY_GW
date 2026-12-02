package com.groupware.board.controller;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.board.entity.BoardAttachmentEntity;
import com.groupware.board.repository.BoardAttachmentRepository;
import com.groupware.board.service.BoardFileValidatorService;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.Map;

/**
 * [antwork BoardFileController 패턴 + 글로벌 Edge 캐싱 & ABAC DOWNLOAD 통제]
 * - 업로드: 확장자/용량/Path Traversal 검증 후 법인별 디렉터리(운영 시 S3/MinIO)에 저장
 * - 다운로드: ABAC 정책으로 사외망 INTERNAL/CONFIDENTIAL 파일 다운로드를 차단하고,
 *   PUBLIC 파일만 중국/베트남 Edge 캐시 헤더를 허용합니다.
 */
@RestController
@RequestMapping("/api/v1/boards/{boardId}/posts/{postId}/files")
public class BoardFileController {

    private final EntityManager em;
    private final TenantRlsHelper rlsHelper;
    private final BoardAttachmentRepository attachmentRepo;
    private final BoardFileValidatorService validator;
    private final PolicyEvaluator policyEvaluator;

    @Value("${groupware.storage.local-root:./storage/board-files}")
    private String storageRoot;

    public BoardFileController(
        EntityManager em, TenantRlsHelper rlsHelper,
        BoardAttachmentRepository attachmentRepo, BoardFileValidatorService validator,
        PolicyEvaluator policyEvaluator
    ) {
        this.em = em; this.rlsHelper = rlsHelper;
        this.attachmentRepo = attachmentRepo; this.validator = validator;
        this.policyEvaluator = policyEvaluator;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public BoardAttachmentEntity upload(
        AuthContext ctx,
        @PathVariable Long boardId,
        @PathVariable Long postId,
        @RequestParam("file") MultipartFile file,
        @RequestParam(defaultValue = "INTERNAL") String securityLevel
    ) throws Exception {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        String safeKey = validator.validateAndGenerateSafeKey(file, ctx.activeCompanyCode());

        Path targetPath = Path.of(storageRoot).resolve(safeKey).normalize();
        Files.createDirectories(targetPath.getParent());
        Files.copy(file.getInputStream(), targetPath, StandardCopyOption.REPLACE_EXISTING);

        return attachmentRepo.save(BoardAttachmentEntity.builder()
            .postId(postId)
            .companyCode(ctx.activeCompanyCode())
            .originalName(file.getOriginalFilename())
            .storedKey(safeKey)
            .contentType(file.getContentType() != null ? file.getContentType() : MediaType.APPLICATION_OCTET_STREAM_VALUE)
            .fileSizeBytes(file.getSize())
            .securityLevel(securityLevel)
            .uploadedBy(ctx.userId())
            .uploadedAtUtc(Instant.now())
            .build());
    }

    @GetMapping("/{fileId}/download")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "DOWNLOAD")
    public ResponseEntity<Resource> download(
        AuthContext ctx,
        @PathVariable Long boardId,
        @PathVariable Long postId,
        @PathVariable Long fileId
    ) throws Exception {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        BoardAttachmentEntity meta = attachmentRepo.findById(fileId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "첨부파일을 찾을 수 없습니다."));

        // 실제 파일의 법인/보안등급 기준 ABAC 재검증
        AuthzDecision decision = policyEvaluator.evaluate(ctx, "BOARD_POST", "DOWNLOAD", Map.of(
            "company_code", meta.getCompanyCode(),
            "security_level", meta.getSecurityLevel(),
            "resource_id", String.valueOf(meta.getFileId())
        ));
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }

        Path filePath = Path.of(storageRoot).resolve(meta.getStoredKey()).normalize();
        Resource resource = new UrlResource(filePath.toUri());
        if (!resource.exists()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "저장소에서 파일을 찾을 수 없습니다.");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(meta.getContentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
            .filename(meta.getOriginalName(), StandardCharsets.UTF_8).build());

        // 보안등급별 글로벌 Edge 캐시 정책 분기
        if ("PUBLIC".equalsIgnoreCase(meta.getSecurityLevel())) {
            headers.setCacheControl(CacheControl.maxAge(java.time.Duration.ofHours(12)).cachePublic());
        } else {
            headers.setCacheControl(CacheControl.noStore().mustRevalidate());
        }

        return new ResponseEntity<>(resource, headers, HttpStatus.OK);
    }
}
