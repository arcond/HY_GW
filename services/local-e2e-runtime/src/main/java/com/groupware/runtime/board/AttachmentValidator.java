package com.groupware.runtime.board;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/**
 * [첨부파일 검증]
 * - 확장자 화이트리스트: 실행 파일·스크립트·HTML(.exe, .sh, .jsp, .html, .svg 등)은 받지 않는다.
 * - 파일 시그니처(매직 바이트)가 확장자와 맞아야 한다 (확장자만 바꾼 실행 파일 차단).
 * - Content-Type은 클라이언트 값을 믿지 않고 확장자로 서버가 정한다 (브라우저가 HTML/스크립트로 해석하는 것 차단).
 * - 파일명은 경로 문자·제어 문자를 거부한다. 저장 경로에는 파일명을 쓰지 않는다 (UUID 키 사용).
 */
public final class AttachmentValidator {

    public static final long MAX_FILE_BYTES = 20L * 1024 * 1024; // 20MB
    private static final int MAX_NAME_LENGTH = 200;

    /** 허용 확장자 → 응답 Content-Type */
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
        Map.entry("pdf", "application/pdf"),
        Map.entry("png", "image/png"),
        Map.entry("jpg", "image/jpeg"),
        Map.entry("jpeg", "image/jpeg"),
        Map.entry("gif", "image/gif"),
        Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("zip", "application/zip"),
        Map.entry("txt", "text/plain; charset=UTF-8"),
        Map.entry("csv", "text/csv; charset=UTF-8")
    );

    private static final byte[] PDF = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF87 = "GIF87a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GIF89 = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZIP = {'P', 'K', 0x03, 0x04};

    private AttachmentValidator() {}

    /** 검증 결과: 정리된 원본 파일명, 소문자 확장자, 서버가 정한 Content-Type */
    public record Validated(String originalName, String extension, String contentType) {}

    public static Validated validate(String originalFilename, byte[] content) {
        if (content == null || content.length == 0) {
            throw bad("업로드할 파일이 비어 있습니다.");
        }
        if (content.length > MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "첨부파일은 20MB 이하만 업로드할 수 있습니다.");
        }
        String name = originalFilename == null ? "" : originalFilename.strip();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH
            || name.contains("..") || name.contains("/") || name.contains("\\")
            || name.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7F)) {
            throw bad("허용되지 않은 파일명입니다.");
        }
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String contentType = CONTENT_TYPES.get(ext);
        if (contentType == null) {
            throw bad("허용되지 않은 파일 형식입니다: " + (ext.isEmpty() ? "(확장자 없음)" : ext));
        }
        if (!signatureMatches(ext, content)) {
            throw bad("파일 내용이 확장자(" + ext + ")와 일치하지 않습니다.");
        }
        return new Validated(name, ext, contentType);
    }

    private static boolean signatureMatches(String ext, byte[] c) {
        return switch (ext) {
            case "pdf" -> startsWith(c, PDF);
            case "png" -> startsWith(c, PNG);
            case "jpg", "jpeg" -> startsWith(c, JPEG);
            case "gif" -> startsWith(c, GIF87) || startsWith(c, GIF89);
            case "docx", "xlsx", "pptx", "zip" -> startsWith(c, ZIP);
            // 텍스트: 앞부분에 NUL 바이트가 있으면 바이너리로 보고 거부
            case "txt", "csv" -> !containsNul(c, 8192);
            default -> false;
        };
    }

    private static boolean startsWith(byte[] c, byte[] prefix) {
        return c.length >= prefix.length && Arrays.equals(c, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static boolean containsNul(byte[] c, int limit) {
        for (int i = 0; i < Math.min(c.length, limit); i++) {
            if (c[i] == 0) return true;
        }
        return false;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
