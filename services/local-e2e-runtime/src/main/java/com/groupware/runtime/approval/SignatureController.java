package com.groupware.runtime.approval;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * [전자서명] 본인 서명 이미지 저장·조회 (활성 법인 단위)
 * - 보안 의도: 사용자 ID는 요청 값이 아니라 로그인 컨텍스트에서만 가져온다 (타인 서명 덮어쓰기 차단).
 */
@RestController
@RequestMapping("/bff/v1/approvals/signatures")
public class SignatureController {

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;

    public SignatureController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
    }

    @PostMapping
    @Transactional
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "CREATE")
    public Map<String, Object> saveSignature(AuthContext ctx, @RequestBody Map<String, String> req) throws Exception {
        rlsAudit.applyRls(ctx);
        String dataUrl = req.getOrDefault("imageBase64", "");
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(dataUrl.getBytes(StandardCharsets.UTF_8)));
        jdbc.update(
            "INSERT INTO user_signatures (user_id, company_code, mime_type, image_base64, sha256_checksum, updated_at_utc) " +
            "VALUES (?, ?, 'image/png', ?, ?, (NOW() AT TIME ZONE 'UTC')) " +
            "ON CONFLICT (user_id, company_code) DO UPDATE SET image_base64 = EXCLUDED.image_base64, sha256_checksum = EXCLUDED.sha256_checksum, updated_at_utc = EXCLUDED.updated_at_utc",
            ctx.userId(), ctx.activeCompanyCode(), dataUrl, checksum
        );
        rlsAudit.recordAudit(ctx, "approval-service", "SIGNATURE", ctx.userId(), "CREATE", "ALLOW");
        return Map.of("saved", true, "sha256Checksum", checksum);
    }

    @GetMapping("/me")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "APPROVAL_DOC", action = "READ")
    public Map<String, Object> getSignature(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT image_base64, sha256_checksum, updated_at_utc FROM user_signatures WHERE user_id = ? AND company_code = ?",
            ctx.userId(), ctx.activeCompanyCode()
        );
        return rows.isEmpty() ? Map.of("exists", false) : rows.get(0);
    }
}
