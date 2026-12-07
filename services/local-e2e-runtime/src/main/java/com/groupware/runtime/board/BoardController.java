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

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.groupware.runtime.board.BoardAccess.isSystemAdmin;
import static com.groupware.runtime.board.BoardAccess.roleCsv;

/**
 * [게시판] 목록 + 관리자 게시판 추가 + 게시글(목록/검색/상세/수정/삭제) + 비밀댓글 + 읽음확인
 * - 보안 의도: 게시판의 read_roles/write_roles 와 활성 법인(또는 ALL, 또는 공유받은 법인)을 함께 확인한다.
 *   보이지 않는 게시판·게시글은 존재 여부도 노출하지 않는다(404).
 */
@RestController
@RequestMapping("/bff/v1")
public class BoardController {

    private static final String SECRET_COMMENT_MASK = "비밀 댓글입니다.";
    private static final String CONFIDENTIAL_MASK = "[대외비] 정규직 + 사내망/VPN 접속 시에만 본문을 열람할 수 있습니다.";
    private static final String CONFIDENTIAL_ATTACHMENT_MASK = "[대외비 첨부파일]";
    private static final String CONFIDENTIAL_COMMENT_MASK = "[대외비 댓글]";

    /** 게시판 역할 지정에 허용되는 값 (임의 문자열 저장 차단) */
    private static final Set<String> BOARD_ROLE_VALUES = Set.of("EMPLOYEE", "DEPT_HEAD", "ENTITY_HEAD", "HR_ADMIN", "SYSTEM_ADMIN");

    private static final Set<Integer> PAGE_SIZES = Set.of(20, 40, 60, 80);
    private static final Set<String> SEARCH_FIELDS = Set.of("TITLE_CONTENT", "TITLE", "AUTHOR");
    private static final int MAX_QUERY_LENGTH = 100;
    private static final int MAX_SHARED_COMPANIES = 10;
    private static final Pattern COMPANY_CODE = Pattern.compile("^[A-Z]{2,10}$");

    private final JdbcTemplate jdbc;
    private final DbAuditAndRlsSupport rlsAudit;
    private final ResourceAuthorizer authorizer;
    private final BoardAccess access;

    public BoardController(JdbcTemplate jdbc, DbAuditAndRlsSupport rlsAudit, ResourceAuthorizer authorizer, BoardAccess access) {
        this.jdbc = jdbc;
        this.rlsAudit = rlsAudit;
        this.authorizer = authorizer;
        this.access = access;
    }

    @GetMapping("/boards")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<Map<String, Object>> listBoards(AuthContext ctx) {
        rlsAudit.applyRls(ctx);
        // read_roles에 사용자 역할이 하나라도 있는 게시판만 노출 (SYSTEM_ADMIN은 전체). 활성 법인에 공유된 타 법인 게시판 포함.
        String roleCsv = roleCsv(ctx);
        List<Map<String, Object>> boards = jdbc.queryForList(
            "SELECT b.board_id, b.company_code, b.board_code, b.board_name, b.description, b.allow_secret_comment, b.allow_attachment, b.track_read_receipt, " +
            "(b.write_roles && string_to_array(?, ',') OR ?) AS can_write, " +
            "(b.company_code <> 'ALL' AND b.company_code <> ?) AS shared, " +
            "COALESCE((SELECT string_agg(s.company_code, ',' ORDER BY s.company_code) FROM board_shared_companies s WHERE s.board_id = b.board_id), '') AS shared_companies " +
            "FROM board_masters b WHERE b.active_yn = TRUE AND (b.company_code IN ('ALL', ?) OR b.board_id IN (SELECT gw_shared_board_ids())) " +
            "AND (b.read_roles && string_to_array(?, ',') OR ?) ORDER BY b.board_id ASC",
            roleCsv, isSystemAdmin(ctx), ctx.activeCompanyCode(), ctx.activeCompanyCode(), roleCsv, isSystemAdmin(ctx)
        );
        for (Map<String, Object> b : boards) {
            String csv = String.valueOf(b.get("shared_companies"));
            b.put("shared_companies", csv.isEmpty() ? List.of() : List.of(csv.split(",")));
        }
        return boards;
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
        List<String> shared = validatedSharedCompanies(req.get("sharedCompanies"), company);

        Long boardId = jdbc.queryForObject(
            "INSERT INTO board_masters (company_code, board_code, board_name, description, read_roles, write_roles, allow_secret_comment, allow_attachment, track_read_receipt, created_by) " +
            "VALUES (?, ?, ?, ?, string_to_array(?, ','), string_to_array(?, ','), ?, TRUE, ?, ?) RETURNING board_id",
            Long.class, company, code, name, desc, readRoles, writeRoles, secret, receipt, ctx.userId()
        );
        for (String sharedCompany : shared) {
            jdbc.update("INSERT INTO board_shared_companies (board_id, company_code, created_by) VALUES (?, ?, ?)",
                boardId, sharedCompany, ctx.userId());
        }
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_MASTER", String.valueOf(boardId), "ADMIN_MANAGE", "ALLOW");
        return Map.of("boardId", boardId, "companyCode", company, "boardCode", code, "boardName", name,
            "readRoles", List.of(readRoles.split(",")), "writeRoles", List.of(writeRoles.split(",")),
            "sharedCompanies", shared);
    }

    @GetMapping("/boards/{boardId}/posts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public Map<String, Object> listPosts(AuthContext ctx, @PathVariable Long boardId,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         @RequestParam(defaultValue = "TITLE_CONTENT") String field,
                                         @RequestParam(required = false) String q,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to) {
        rlsAudit.applyRls(ctx);
        access.requireVisibleBoard(ctx, boardId);
        if (!PAGE_SIZES.contains(size)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size는 20, 40, 60, 80 중 하나여야 합니다.");
        }
        if (page < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page는 1 이상이어야 합니다.");
        }
        if (!SEARCH_FIELDS.contains(field)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "허용되지 않은 검색 범위입니다.");
        }
        String query = q == null ? "" : q.trim();
        if (query.length() > MAX_QUERY_LENGTH || query.indexOf('\0') >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "검색어는 " + MAX_QUERY_LENGTH + "자 이하여야 합니다.");
        }
        LocalDate fromDate = parseDate(from);
        LocalDate toDate = parseDate(to);

        // 조건 조각은 고정 문자열이고 모든 값은 바인드 파라미터로만 전달한다.
        StringBuilder where = new StringBuilder("p.board_id = ? AND p.deleted_at_utc IS NULL");
        List<Object> params = new ArrayList<>();
        params.add(boardId);
        if (!query.isEmpty()) {
            String like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            if ("TITLE".equals(field)) {
                where.append(" AND p.title ILIKE ? ESCAPE '\\'");
                params.add(like);
            } else if ("AUTHOR".equals(field)) {
                where.append(" AND p.author_user_id ILIKE ? ESCAPE '\\'");
                params.add(like);
            } else {
                // 대외비 본문은 열람 불가 조건이면 검색 대상에서 제외 (검색 결과로 본문 내용을 유추하는 것을 차단)
                where.append(" AND (p.title ILIKE ? ESCAPE '\\' OR (p.content_html ILIKE ? ESCAPE '\\' AND (p.security_level <> 'CONFIDENTIAL' OR ?)))");
                params.add(like);
                params.add(like);
                params.add(SecurityLevels.canViewConfidential(ctx));
            }
        }
        if (fromDate != null) {
            where.append(" AND p.created_at_utc >= ?");
            params.add(fromDate.atStartOfDay().atOffset(ZoneOffset.UTC));
        }
        if (toDate != null) {
            where.append(" AND p.created_at_utc < ?");
            params.add(toDate.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
        }

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM board_posts p WHERE " + where, Long.class, params.toArray());
        List<Object> listParams = new ArrayList<>(params);
        listParams.add(size);
        listParams.add((long) (page - 1) * size);
        List<Map<String, Object>> items = jdbc.queryForList(
            "SELECT p.post_id, p.board_id, p.company_code, p.author_user_id, p.title, p.security_level, p.is_pinned, p.view_count, " +
            "(SELECT COUNT(*) FROM board_comments c WHERE c.post_id = p.post_id) AS comment_count, " +
            "(SELECT COUNT(*) FROM board_attachments a WHERE a.post_id = p.post_id) AS attachment_count, " +
            "p.created_at_utc, p.updated_at_utc FROM board_posts p WHERE " + where +
            " ORDER BY p.is_pinned DESC, p.post_id DESC LIMIT ? OFFSET ?",
            listParams.toArray()
        );
        return Map.of("items", items, "total", total == null ? 0L : total, "page", page, "size", size);
    }

    @GetMapping("/boards/posts/{postId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public Map<String, Object> getPost(AuthContext ctx, @PathVariable Long postId) {
        rlsAudit.applyRls(ctx);
        access.requireVisiblePost(ctx, postId); // 안 보이는/삭제된 게시글은 404
        // 타 법인 행은 RLS 때문에 직접 UPDATE 할 수 없으므로 SECURITY DEFINER 함수로만 조회수를 올린다.
        jdbc.queryForObject("SELECT gw_bump_post_view(?)", Integer.class, postId);
        jdbc.update(
            "INSERT INTO board_read_receipts (post_id, user_id, company_code) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            postId, ctx.userId(), ctx.activeCompanyCode()
        );
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT post_id, board_id, company_code, author_user_id, title, content_html, security_level, is_pinned, view_count, created_at_utc, updated_at_utc " +
            "FROM board_posts WHERE post_id = ? AND deleted_at_utc IS NULL",
            postId
        );
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        Map<String, Object> post = rows.get(0);
        fillPostDetail(ctx, post);
        post.put("can_edit", isAuthorOrAdmin(ctx, String.valueOf(post.get("author_user_id")))
            && !("CONFIDENTIAL".equals(post.get("security_level")) && !SecurityLevels.canViewConfidential(ctx))
            && (ctx.activeCompanyCode().equals(String.valueOf(post.get("company_code")))
                || ("ALL".equals(post.get("company_code")) && ctx.hasAnyRole(List.of("SYSTEM_ADMIN")))));
        return post;
    }

    @PostMapping("/boards/{boardId}/posts")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> createPost(AuthContext ctx, @PathVariable Long boardId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> board = access.requireVisibleBoard(ctx, boardId);
        // 게시판별 쓰기 역할(write_roles)이 없으면 403 (예: 공지 게시판은 HR_ADMIN만 작성)
        if (!Boolean.TRUE.equals(board.get("can_write"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 게시판에 글을 쓸 권한이 없습니다.");
        }
        // 글은 작성자의 활성 법인으로 저장한다(공유 게시판의 타 법인 작성자도 자기 법인 행). ALL 게시판만 ALL 유지.
        String targetCompany = "ALL".equals(String.valueOf(board.get("company_code"))) ? "ALL" : ctx.activeCompanyCode();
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

    @PutMapping("/boards/posts/{postId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "UPDATE")
    public Map<String, Object> updatePost(AuthContext ctx, @PathVariable Long postId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        Map<String, Object> post = requireModifiablePost(ctx, postId);
        Object rawTitle = req.get("title");
        if (rawTitle == null || String.valueOf(rawTitle).isBlank() || String.valueOf(rawTitle).length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "제목은 1~255자여야 합니다.");
        }
        if (!(req.get("content") instanceof String)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "본문(content)은 필수입니다.");
        }
        String secLevel = SecurityLevels.requireValid(req.getOrDefault("securityLevel", post.get("security_level")));
        boolean canPin = ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"));

        int updated = jdbc.update(
            "UPDATE board_posts SET title = ?, content_html = ?, security_level = ?, " +
            "is_pinned = CASE WHEN ? THEN ? ELSE is_pinned END, updated_at_utc = now() " +
            "WHERE post_id = ? AND deleted_at_utc IS NULL",
            String.valueOf(rawTitle), String.valueOf(req.getOrDefault("content", "")), secLevel,
            canPin, Boolean.TRUE.equals(req.get("isPinned")), postId
        );
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        // 첨부는 게시글 등급을 복사해 두므로 등급 변경 시 함께 맞춘다 (대외비로 올린 글의 첨부가 내부 등급으로 남는 것을 차단)
        jdbc.update("UPDATE board_attachments SET security_level = ? WHERE post_id = ?", secLevel, postId);
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_POST", String.valueOf(postId), "UPDATE", "ALLOW");
        return Map.of("postId", postId);
    }

    @DeleteMapping("/boards/posts/{postId}")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "DELETE")
    public Map<String, Object> deletePost(AuthContext ctx, @PathVariable Long postId) {
        rlsAudit.applyRls(ctx);
        requireModifiablePost(ctx, postId);
        // 소프트 삭제: 행은 남기고 모든 조회·첨부·댓글 경로에서 제외된다
        int updated = jdbc.update(
            "UPDATE board_posts SET deleted_at_utc = now(), deleted_by = ? WHERE post_id = ? AND deleted_at_utc IS NULL",
            ctx.userId(), postId
        );
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        rlsAudit.recordAudit(ctx, "board-service", "BOARD_POST", String.valueOf(postId), "DELETE", "ALLOW");
        return Map.of("deleted", true);
    }

    @PostMapping("/boards/posts/{postId}/comments")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public Map<String, Object> addComment(AuthContext ctx, @PathVariable Long postId, @RequestBody Map<String, Object> req) {
        rlsAudit.applyRls(ctx);
        // 볼 수 있는(소유·ALL·공유) 게시판의 삭제되지 않은 게시글에만 댓글 허용 — 그 외는 존재 여부도 노출하지 않음(404)
        Map<String, Object> post = access.requireVisiblePost(ctx, postId);
        // 댓글도 게시판 쓰기 역할(write_roles)이 있어야 한다 (글쓰기와 같은 규칙)
        if (!Boolean.TRUE.equals(post.get("can_write"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이 게시판에 댓글을 쓸 권한이 없습니다.");
        }
        // 대외비 글을 열람할 수 없는 사람(정규직+사내망 밖)은 댓글도 쓸 수 없다
        if ("CONFIDENTIAL".equals(post.get("security_level")) && !SecurityLevels.canViewConfidential(ctx)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "대외비 게시글은 정규직 + 사내망/VPN 접속 시에만 댓글을 쓸 수 있습니다.");
        }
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
        access.requireVisiblePost(ctx, postId); // 안 보이는 게시글 읽음 처리 차단
        jdbc.update(
            "INSERT INTO board_read_receipts (post_id, user_id, company_code) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            postId, ctx.userId(), ctx.activeCompanyCode()
        );
        return Map.of("read", true);
    }

    /** 수정·삭제 대상 게시글: 안 보이면 404, 작성자/SYSTEM_ADMIN이 아니거나 활성 법인 글이 아니면 403 */
    private Map<String, Object> requireModifiablePost(AuthContext ctx, Long postId) {
        Map<String, Object> post = access.requireVisiblePost(ctx, postId);
        String postCompany = String.valueOf(post.get("company_code"));
        if (!isAuthorOrAdmin(ctx, String.valueOf(post.get("author_user_id")))
            || !(ctx.activeCompanyCode().equals(postCompany) || "ALL".equals(postCompany))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "게시글 작성자 또는 시스템 관리자만 수정·삭제할 수 있습니다.");
        }
        // 대외비 열람 조건(정규직+사내망) 밖에서는 가림 본문 덮어쓰기·등급 하향을 막는다
        if ("CONFIDENTIAL".equals(post.get("security_level")) && !SecurityLevels.canViewConfidential(ctx)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "대외비 게시글은 정규직 + 사내망/VPN 접속 시에만 수정·삭제할 수 있습니다.");
        }
        // ALL 글은 정책 엔진이 SYSTEM_ADMIN 외 변경을 거부한다
        authorizer.require(ctx, "BOARD_POST", "UPDATE", Map.of("company_code", postCompany));
        return post;
    }

    private static boolean isAuthorOrAdmin(AuthContext ctx, String authorUserId) {
        return ctx.userId().equals(authorUserId) || isSystemAdmin(ctx);
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            LocalDate d = LocalDate.parse(raw.trim());
            if (d.getYear() < 1970 || d.getYear() > 9999) throw new DateTimeParseException("range", raw, 0);
            return d;
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "날짜는 yyyy-MM-dd 형식이어야 합니다.");
        }
    }

    /** 게시글 행에 첨부·댓글·읽음 수를 채운다 (대외비 본문/파일명 마스킹, 비밀댓글 마스킹 포함) */
    private void fillPostDetail(AuthContext ctx, Map<String, Object> post) {
        Long postId = ((Number) post.get("post_id")).longValue();
        String postAuthor = String.valueOf(post.get("author_user_id"));

        // 대외비 게시글: 정규직 + 사내망이 아니면 본문을 내려보내지 않는다
        boolean maskConfidential = "CONFIDENTIAL".equals(String.valueOf(post.get("security_level"))) && !SecurityLevels.canViewConfidential(ctx);
        if (maskConfidential) {
            post.put("content_html", CONFIDENTIAL_MASK);
        }

        // 첨부 메타데이터 (저장 키는 내려보내지 않는다). 대외비 열람 조건이 안 되면 파일명도 가린다 (파일명으로 내용 유추 차단).
        List<Map<String, Object>> attachments = jdbc.queryForList(
            "SELECT file_id, original_name, content_type, file_size_bytes, security_level, uploaded_at_utc " +
            "FROM board_attachments WHERE post_id = ? ORDER BY file_id ASC",
            postId
        );
        if (maskConfidential) {
            attachments.forEach(a -> a.put("original_name", CONFIDENTIAL_ATTACHMENT_MASK));
        }
        post.put("attachments", attachments);

        List<Map<String, Object>> comments = jdbc.queryForList(
            "SELECT comment_id, author_user_id, content, is_secret, created_at_utc FROM board_comments WHERE post_id = ? ORDER BY comment_id ASC",
            postId
        );
        // 비밀댓글: 댓글 작성자·게시글 작성자·시스템 관리자만 내용 열람. 그 외에는 서버에서 내용을 지운다.
        for (Map<String, Object> c : comments) {
            // 대외비 글의 댓글은 본문과 같은 조건으로 가린다 (댓글로 본문 내용이 새는 것 차단)
            if (maskConfidential) {
                c.put("content", CONFIDENTIAL_COMMENT_MASK);
            } else if (Boolean.TRUE.equals(c.get("is_secret")) && !canReadSecretComment(ctx, String.valueOf(c.get("author_user_id")), postAuthor)) {
                c.put("content", SECRET_COMMENT_MASK);
                c.put("author_user_id", "익명");
            }
        }
        post.put("comments", comments);
        Integer readCount = jdbc.queryForObject("SELECT COUNT(*) FROM board_read_receipts WHERE post_id = ?", Integer.class, postId);
        post.put("readCount", readCount != null ? readCount : 0);
    }

    /** 공유 법인 코드 검증: 배열, 형식, 존재, 게시판 법인과 다름, 최대 10개, ALL 게시판은 공유 불가 */
    private List<String> validatedSharedCompanies(Object raw, String boardCompany) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "공유 법인은 배열이어야 합니다.");
        }
        Set<String> codes = new TreeSet<>();
        for (Object o : list) {
            String c = String.valueOf(o).trim().toUpperCase(Locale.ROOT);
            if (!COMPANY_CODE.matcher(c).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "법인 코드 형식이 올바르지 않습니다.");
            }
            if (c.equals(boardCompany)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "게시판 소유 법인은 공유 대상에 포함할 수 없습니다.");
            }
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM companies WHERE company_code = ?", Integer.class, c);
            if (exists == null || exists == 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "존재하지 않는 법인입니다: " + c);
            }
            codes.add(c);
        }
        if (codes.size() > MAX_SHARED_COMPANIES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "공유 법인은 최대 " + MAX_SHARED_COMPANIES + "개까지입니다.");
        }
        if (!codes.isEmpty() && "ALL".equals(boardCompany)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "전사 공통(ALL) 게시판은 법인 공유를 지정할 수 없습니다.");
        }
        return List.copyOf(codes);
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
