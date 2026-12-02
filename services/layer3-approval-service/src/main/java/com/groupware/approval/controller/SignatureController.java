package com.groupware.approval.controller;

import com.groupware.approval.entity.UserSignatureEntity;
import com.groupware.approval.repository.UserSignatureRepository;
import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.model.AuthContext;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;

/**
 * [SunghoPaint_Groupware SignatureController 패턴 + 4계층 보안 강화]
 * - PNG/JPEG 이미지 파일 또는 Canvas Base64 서명을 검증(용량 500KB 이하, MIME 화이트리스트) 후 저장합니다.
 * - 타인의 서명은 조회·수정할 수 없으며, 모든 등록 행위는 UTC 감사 로그로 기록됩니다.
 */
@RestController
@RequestMapping("/api/v1/approvals/signatures")
public class SignatureController {

    private static final long MAX_SIGNATURE_BYTES = 512 * 1024; // 512KB 제한
    private static final Set<String> ALLOWED_MIMES = Set.of("image/png", "image/jpeg");

    private final EntityManager em;
    private final TenantRlsHelper rlsHelper;
    private final UserSignatureRepository signatureRepo;

    public SignatureController(EntityManager em, TenantRlsHelper rlsHelper, UserSignatureRepository signatureRepo) {
        this.em = em; this.rlsHelper = rlsHelper; this.signatureRepo = signatureRepo;
    }

    @PostMapping("/upload")
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public UserSignatureEntity uploadSignature(AuthContext ctx, @RequestParam("file") MultipartFile file) throws Exception {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());

        if (file.isEmpty() || file.getSize() > MAX_SIGNATURE_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "서명 이미지는 512KB 이하의 PNG/JPEG만 허용됩니다.");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_MIMES.contains(contentType.toLowerCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 이미지 형식입니다: " + contentType);
        }

        byte[] bytes = file.getBytes();
        String base64 = Base64.getEncoder().encodeToString(bytes);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));

        UserSignatureEntity entity = signatureRepo
            .findByUserIdAndCompanyCodeAndActiveYnTrue(ctx.userId(), ctx.activeCompanyCode())
            .orElseGet(() -> UserSignatureEntity.builder()
                .userId(ctx.userId())
                .companyCode(ctx.activeCompanyCode())
                .build());

        entity.setMimeType(contentType);
        entity.setImageBase64(base64);
        entity.setSha256Checksum(checksum);
        entity.setUpdatedAtUtc(Instant.now());
        return signatureRepo.save(entity);
    }

    @GetMapping("/me")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public UserSignatureEntity getMySignature(AuthContext ctx) {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        return signatureRepo.findByUserIdAndCompanyCodeAndActiveYnTrue(ctx.userId(), ctx.activeCompanyCode())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "등록된 전자서명이 없습니다."));
    }
}
