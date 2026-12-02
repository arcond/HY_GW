package com.groupware.board.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;
import java.util.UUID;

/**
 * [antwork BoardFileValidatorService 패턴 + 보안 검증 강화]
 * - 허용 확장자 화이트리스트(실행 파일 .exe/.sh/.jsp 등 차단)
 * - 최대 용량(20MB) 검증 및 Path Traversal(../) 차단용 UUID 저장 키 발급
 */
@Service
public class BoardFileValidatorService {

    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024; // 20MB
    private static final Set<String> ALLOWED_EXTS = Set.of(
        "pdf", "docx", "xlsx", "pptx", "png", "jpg", "jpeg", "gif", "txt", "csv", "zip"
    );

    public String validateAndGenerateSafeKey(MultipartFile file, String companyCode) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "업로드할 파일이 비어 있습니다.");
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "첨부파일은 20MB 이하만 업로드할 수 있습니다.");
        }
        String original = file.getOriginalFilename();
        if (original == null || original.contains("..") || original.contains("/") || original.contains("\\")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 파일명입니다.");
        }
        int dot = original.lastIndexOf('.');
        String ext = (dot > 0) ? original.substring(dot + 1).toLowerCase() : "";
        if (!ALLOWED_EXTS.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 파일 확장자입니다: " + ext);
        }
        // 법인별 물리/객체 스토리지 프리픽스 분리 (예: KR/uuid.pdf)
        return companyCode + "/" + UUID.randomUUID() + "." + ext;
    }
}
