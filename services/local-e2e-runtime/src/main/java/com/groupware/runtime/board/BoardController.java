package com.groupware.runtime.board;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.runtime.common.DbAuditAndRlsSupport;
import com.groupware.runtime.common.ResourceAuthorizer;
import com.groupware.runtime.common.SecurityLevels;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * [게시판] 목록 + 관리자 게시판 추가 + 게시글 + 비밀댓글 + 읽음확인
 * - 보안 의도: 게시판의 read_roles/write_roles 와 활성 법인(또는 ALL)을 함께 확인한다.
 *   보이지 않는 게시판·게시글은 존재 여부도 노출하지 않는다(404).
 */
@RestController
@RequestMapping("/bff/v1")
public class BoardController {

    private static final String SECRET_COMMENT_MASK = "비밀 댓글입니다.";
    private static final String CONFIDENTIAL_MASK = "[대외비] 정규직 + 사내망/VPN 접속 시에만 본문을 열람할 수 있습니다.";

    /** 게시판 역할 지정에 허용되는 값 (임의 문자열 저장 차단) */
    private static final Set<String> BOARD_ROLE_VALUES = Set.of("EMPLOYEE", "DEPT_HEAD", "ENTITY_HEAD", "HR_ADMIN", "SYSTEM_ADMIN");

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;

    public BoardController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
    }

    @GetMapping("/boards")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listBoards(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        // read_roles에 사용자 역할이 하나라도 있는 게시판만 노출 (SYSTEM_ADMIN은 전체)
        String roleCsv = roleCsv(ctx);
        return jdbc.queryForList(
            "SELECT board_id, company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt, " +
            "(write_roles && string_to_array(?, ',') OR ?) AS can_write " +
            "FROM board_masters WHERE active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "AND (read_roles && string_to_array(?, ',') OR ?) ORDER BY board_id ASC",
            roleCsv, isSystemAdmin(ctx), ctx.activeCompanyCode(), roleCsv, isSystemAdmin(ctx)
        );
    }

    @PostMapping("/admin/boards")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_MASTER", action = "ADMIN_MANAGE")
    public Map<String, Object> createBoard(AuthContext ctx, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        String company = String.valueOf(req.getOrDefault("companyCode", ctx.activeCompanyCode())).trim().toUpperCase(Locale.ROOT);
        // 관리자는 활성 법인 게시판만 추가 가능. 전사 공통(ALL)은 SYSTEM_ADMIN만.
        authorizer.require(ctx, "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", company));
        String code = String.valueOf(req.get("boardCode")).toUpperCase();
        String name = String.valueOf(req.get("boardName"));
        String desc = String.valueOf(req.getOrDefault("description", company + " 법인 게시판"));
        boolean secret = Boolean.TRUE.equals(req.get("allowSecretComment"));
        boolean receipt = Boolean.TRUE.equals(req.get("trackReadReceipt"));
        String readRoles = validatedRoleCsv(req.get("readRoles"));
        String writeRoles = validatedRoleCsv(req.get("writeRoles"));

        Long boardId = jdbc.queryForObject(
            "INSERT INTO board_masters (company_code, board_code, board_name, description, read_roles, write_roles, allow_secret_comment, allow_attachment, track_read_receipt, created_by) " +
            "VALUES (?, ?, ?, ?, string_to_array(?, ','), string_to_array(?, ','), ?, TRUE, ?, ?) RETURNING board_id",
            Long.class, company, code, name, desc, readRoles, writeRoles, secret, receipt, ctx.userId()
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_MASTER", String.valueOf(boardId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("boardId", boardId, "companyCode", company, "boardCode", code, "boardName", name,
            "readRoles", List.of(readRoles.split(",")), "writeRoles", List.of(writeRoles.split(",")));
    }

    @GetMapping("/boards/{boardId}/posts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listPosts(AuthContext ctx, @PathVariable Long boardId) {
        rlsAudit.applyRls(ctx);
        requireVisibleBoard(ctx, boardId);
        boolean canViewConfidential = SecurityLevels.canViewConfidential(ctx);
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT post_id, board_id, company_code, author_user_id, title, content_html, security_level, is_pinned, created_at_utc " +
            "FROM board_posts WHERE board_id = ? AND company_code IN ('ALL', ?) ORDER BY is_pinned DESC, post_id DESC",
            boardId, ctx.activeCompanyCode()
        );
        for (Map<String, Object> post : posts) {
            Long postId = ((Number) post.get("post_id")).longValue();
            String postAuthor = String.valueOf(post.get("author_user_id"));

            // 대외비 게시글: 정규직 + 사내망이 아니면 본문을 내려보내지 않는다 (목록 제목만 노출)
            if ("CONFIDENTIAL".equals(String.valueOf(post.get("security_level"))) && !canViewConfidential) {
                post.put("content_html", CONFIDENTIAL_MASK);
            }

            List<Map<String, Object>> comments = jdbc.queryForList(
                "SELECT comment_id, author_user_id, content, is_secret, created_at_utc FROM board_comments WHERE post_id = ? ORDER BY comment_id ASC",
                postId
            );
            // 비밀댓글: 댓글 작성자·게시글 작성자·시스템 관리자만 내용 열람. 그 외에는 서버에서 내용을 지운다.
            for (Map<String, Object> c : comments) {
                if (Boolean.TRUE.equals(c.get("is_secret")) && !canReadSecretComment(ctx, String.valueOf(c.get("author_user_id")), postAuthor)) {
                    c.put("content", SECRET_COMMENT_MASK);
                    c.put("author_user_id", "익명");
                }
            }
            post.put("comments", comments);
            Integer readCount = jdbc.queryForObject("SELECT COUNT(*) FROM board_read_receipts WHERE post_id = ?", Integer.class, postId);
            post.put("readCount", readCount != null ? readCount : 0);
        }
        return posts;
    }

    @PostMapping("/boards/{boardId}/posts")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> createPost(AuthContext ctx, @PathVariable Long boardId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> board = requireVisibleBoard(ctx, boardId);
        // 게시판별 쓰기 역할(write_roles)이 없으면 403 (예: 공지 게시판은 HR_ADMIN만 작성)
        if (!Boolean.TRUE.equals(board.get("can_write"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 게시판에 글을 쓸 권한이 없습니다.");
        }
        String targetCompany = String.valueOf(board.get("company_code"));
        // 전사 공통(ALL) 게시판 글쓰기는 SYSTEM_ADMIN만 (정책 엔진의 ALL 쓰기 규칙)
        authorizer.require(ctx, "BOARD_POST", "CREATE", Map.of("company_code", targetCompany));
        boolean canPin = ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"));
        String postSecLevel = SecurityLevels.requireValid(req.getOrDefault("securityLevel", "INTERNAL"));

        Long postId = jdbc.queryForObject(
            "INSERT INTO board_posts (board_id, company_code, dept_id, author_user_id, title, content_html, security_level, is_pinned) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING post_id",
            Long.class, boardId, targetCompany, ctx.activeDeptId(), ctx.userId(),
            String.valueOf(req.get("title")), String.valueOf(req.getOrDefault("content", "")),
            postSecLevel, canPin && Boolean.TRUE.equals(req.get("isPinned"))
        );
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_POST", String.valueOf(postId), "CREATE", "ALLOW");
        return Map.of("postId", postId);
    }

    @PostMapping("/boards/posts/{postId}/comments")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> addComment(AuthContext ctx, @PathVariable Long postId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        // 활성 법인(또는 전사 공통) 게시판의 게시글에만 댓글 허용 — 타 법인 게시글은 존재 여부도 노출하지 않음(404)
        Map<String, Object> post = requireVisiblePost(ctx, postId);
        boolean secret = Boolean.TRUE.equals(req.get("isSecret"));
        if (secret && !Boolean.TRUE.equals(post.get("allow_secret_comment"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 게시판은 비밀댓글을 허용하지 않습니다.");
        }
        Object rawContent = req.get("content");
        if (rawContent == null || String.valueOf(rawContent).isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "댓글 내용이 필요합니다.");
        }
        Long cid = jdbc.queryForObject(
            "INSERT INTO board_comments (post_id, company_code, author_user_id, content, is_secret) VALUES (?, ?, ?, ?, ?) RETURNING comment_id",
            Long.class, postId, ctx.activeCompanyCode(), ctx.userId(), String.valueOf(rawContent), secret
        );
        // 댓글 작성(비밀댓글 포함) 변경 이력을 같은 트랜잭션으로 감사 기록 — 댓글 저장과 원자적으로 커밋
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_COMMENT", String.valueOf(cid), "CREATE", "ALLOW");
        return Map.of("commentId", cid);
    }

    @PostMapping("/boards/posts/{postId}/read")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public Map<String, Object> markRead(AuthContext ctx, @PathVariable Long postId) {
        rlsAudit.applyRls(ctx);
        requireVisiblePost(ctx, postId); // 타 법인 게시글 읽음 처리 차단
        jdbc.update(
            "INSERT INTO board_read_receipts (post_id, user_id, company_code) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            postId, ctx.userId(), ctx.activeCompanyCode()
        );
        return Map.of("read", true);
    }

    /** 활성 법인 또는 전사 공통(ALL)의 활성 게시판이고 read_roles 를 만족하는지 확인. 아니면 404 */
    private Map<String, Object> requireVisibleBoard(AuthContext ctx, Long boardId) {
        List<Map<String, Object>> boards = jdbc.queryForList(
            "SELECT board_id, company_code, allow_secret_comment, " +
            "(write_roles && string_to_array(?, ',') OR ?) AS can_write FROM board_masters " +
            "WHERE board_id = ? AND active_yn = TRUE AND company_code IN ('ALL', ?) " +
            "AND (read_roles && string_to_array(?, ',') OR ?)",
            roleCsv(ctx), isSystemAdmin(ctx), boardId, ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (boards.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시판을 찾을 수 없습니다.");
        }
        return boards.get(0);
    }

    /** 활성 법인(또는 ALL) 게시판에 속한, 활성 법인(또는 ALL) 게시글인지 확인. 아니면 404 */
    private Map<String, Object> requireVisiblePost(AuthContext ctx, Long postId) {
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT p.post_id, p.board_id, p.company_code, p.author_user_id, m.allow_secret_comment " +
            "FROM board_posts p JOIN board_masters m ON m.board_id = p.board_id AND m.active_yn = TRUE " +
            "WHERE p.post_id = ? AND p.company_code IN ('ALL', ?) AND m.company_code IN ('ALL', ?) " +
            "AND (m.read_roles && string_to_array(?, ',') OR ?)",
            postId, ctx.activeCompanyCode(), ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (posts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        return posts.get(0);
    }

    /** 사용자 역할을 PostgreSQL string_to_array 입력용 CSV로 변환 (역할 값은 서버가 계산한 것만 사용) */
    private static String roleCsv(AuthContext ctx) {
        return String.join(",", new TreeSet<>(ctx.roles()));
    }

    private static boolean isSystemAdmin(AuthContext ctx) {
        return ctx.hasAnyRole(List.of("SYSTEM_ADMIN"));
    }

    /** 요청의 역할 목록을 허용 값으로만 검증. 비어 있으면 EMPLOYEE(전 임직원) */
    private static String validatedRoleCsv(Object raw) {
        if (raw == null) return "EMPLOYEE";
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "역할 목록은 비어 있지 않은 배열이어야 합니다.");
        }
        Set<String> roles = new TreeSet<>();
        for (Object r : list) {
            String role = String.valueOf(r).trim().toUpperCase(Locale.ROOT);
            if (!BOARD_ROLE_VALUES.contains(role)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 게시판 역할입니다: " + role);
            }
            roles.add(role);
        }
        return String.join(",", roles);
    }

    /** 비밀댓글 열람 가능자: 댓글 작성자, 게시글 작성자, 시스템 관리자 */
    private static boolean canReadSecretComment(AuthContext ctx, String commentAuthor, String postAuthor) {
        return ctx.userId().equals(commentAuthor)
            || ctx.userId().equals(postAuthor)
            || isSystemAdmin(ctx);
    }
}
