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

    // ── 양식 HTML 가져오기 전용 검증 (S04) ──────────────────────────────
    // 첨부 허용 목록(CONTENT_TYPES)에는 html 을 넣지 않는다. 이 경로는 파일을 저장·제공하지 않고
    // 메모리에서 문자열로 읽어 변환한 뒤 버리므로, 브라우저가 HTML 로 해석할 일이 없다.

    public static final int MAX_FORM_HTML_BYTES = 1024 * 1024; // 1MB
    private static final java.util.regex.Pattern META_CHARSET =
        java.util.regex.Pattern.compile("<meta[^>]+charset\\s*=\\s*[\"']?\\s*([a-zA-Z0-9_\\-]+)", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.nio.charset.Charset MS949 = java.nio.charset.Charset.forName("x-windows-949");

    /**
     * 양식 HTML 파일 검증 + 디코드. 파일명 규칙은 첨부와 같고, 확장자는 .html/.htm, 1MB 이하, NUL 바이트 거부.
     * 문자 인코딩: UTF-8 BOM → meta charset(euc-kr·ks_c_5601·cp949 면 MS949) → 엄격한 UTF-8 → 엄격한 MS949, 모두 실패하면 400.
     */
    public static String validateFormHtml(String originalFilename, byte[] content) {
        if (content == null || content.length == 0) {
            throw bad("업로드할 파일이 비어 있습니다.");
        }
        if (content.length > MAX_FORM_HTML_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "양식 HTML 파일은 1MB 이하만 올릴 수 있습니다.");
        }
        String name = originalFilename == null ? "" : originalFilename.strip();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH
            || name.contains("..") || name.contains("/") || name.contains("\\")
            || name.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7F)) {
            throw bad("허용되지 않은 파일명입니다.");
        }
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!"html".equals(ext) && !"htm".equals(ext)) {
            throw bad("양식 가져오기는 .html/.htm 파일만 받습니다: " + (ext.isEmpty() ? "(확장자 없음)" : ext));
        }
        if (containsNul(content, content.length)) {
            throw bad("텍스트 HTML 파일이 아닙니다 (바이너리 내용).");
        }
        String text = decodeHtml(content);
        if (text == null) {
            throw bad("파일 문자 인코딩을 읽을 수 없습니다 (UTF-8 또는 EUC-KR만 지원).");
        }
        return text;
    }

    private static String decodeHtml(byte[] c) {
        if (startsWith(c, new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF})) {
            return strictDecode(Arrays.copyOfRange(c, 3, c.length), StandardCharsets.UTF_8);
        }
        // meta 선언은 앞부분 ASCII 로만 찾는다 (선언이 없으면 UTF-8 먼저)
        String head = new String(c, 0, Math.min(c.length, 4096), StandardCharsets.US_ASCII);
        java.util.regex.Matcher m = META_CHARSET.matcher(head);
        if (m.find()) {
            String cs = m.group(1).toLowerCase(Locale.ROOT);
            if (cs.equals("euc-kr") || cs.equals("euckr") || cs.startsWith("ks_c_5601") || cs.equals("cp949") || cs.equals("ms949") || cs.equals("x-windows-949")) {
                return strictDecode(c, MS949);
            }
        }
        String utf8 = strictDecode(c, StandardCharsets.UTF_8);
        return utf8 != null ? utf8 : strictDecode(c, MS949);
    }

    private static String strictDecode(byte[] c, java.nio.charset.Charset cs) {
        try {
            return cs.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(c)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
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
