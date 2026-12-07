package com.groupware.runtime.board;

import com.groupware.authz.model.AuthContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * [게시판 가시성 판정] 게시판·게시글·첨부 API가 같은 규칙을 쓰도록 한 곳에 모은다.
 * - 활성 법인(또는 전사 공통 ALL)의 활성 게시판이어야 하고,
 * - 사용자 역할이 게시판 read_roles 중 하나와 겹쳐야 한다 (SYSTEM_ADMIN은 예외).
 * - 조건을 만족하지 않으면 존재 여부도 알리지 않도록 404로 응답한다.
 * 호출 전에 반드시 같은 트랜잭션에서 rlsAudit.applyRls(ctx)가 실행되어 있어야 한다.
 */
@Component
public class BoardAccess {

    /** 게시판 소유 법인이 ALL/활성 법인이거나, 활성 법인에 공유된 게시판 (바인드 값 1개: 활성 법인). 테이블 별칭 없는 형태 */
    public static final String BOARD_VISIBLE = "(company_code IN ('ALL', ?) OR board_id IN (SELECT gw_shared_board_ids()))";
    /** 위와 같되 별칭 m 을 쓰는 형태 */
    public static final String BOARD_VISIBLE_M = "(m.company_code IN ('ALL', ?) OR m.board_id IN (SELECT gw_shared_board_ids()))";

    private final JdbcTemplate jdbc;

    public BoardAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 사용자 역할을 PostgreSQL string_to_array 입력용 CSV로 변환 (역할 값은 서버가 계산한 것만 사용) */
    public static String roleCsv(AuthContext ctx) {
        return String.join(",", new TreeSet<>(ctx.roles()));
    }

    public static boolean isSystemAdmin(AuthContext ctx) {
        return ctx.hasAnyRole(List.of("SYSTEM_ADMIN"));
    }

    /** 볼 수 있는 게시판이면 행(board_id, company_code, allow_secret_comment, allow_attachment, can_write)을 돌려준다. 아니면 404 */
    public Map<String, Object> requireVisibleBoard(AuthContext ctx, Long boardId) {
        List<Map<String, Object>> boards = jdbc.queryForList(
            "SELECT board_id, company_code, allow_secret_comment, allow_attachment, " +
            "(write_roles && string_to_array(?, ',') OR ?) AS can_write FROM board_masters " +
            "WHERE board_id = ? AND active_yn = TRUE AND " + BOARD_VISIBLE + " " +
            "AND (read_roles && string_to_array(?, ',') OR ?)",
            roleCsv(ctx), isSystemAdmin(ctx), boardId, ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (boards.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시판을 찾을 수 없습니다.");
        }
        return boards.get(0);
    }

    /**
     * 볼 수 있는(소유·ALL·공유) 게시판에 속한, 삭제되지 않은 게시글이면 행을 돌려준다. 아니면 404.
     * 반환 컬럼: post_id, board_id, company_code, author_user_id, security_level, allow_secret_comment, allow_attachment, can_write
     */
    public Map<String, Object> requireVisiblePost(AuthContext ctx, Long postId) {
        List<Map<String, Object>> posts = jdbc.queryForList(
            "SELECT p.post_id, p.board_id, p.company_code, p.author_user_id, p.security_level, " +
            "m.allow_secret_comment, m.allow_attachment, (m.write_roles && string_to_array(?, ',') OR ?) AS can_write " +
            "FROM board_posts p JOIN board_masters m ON m.board_id = p.board_id AND m.active_yn = TRUE " +
            "WHERE p.post_id = ? AND p.deleted_at_utc IS NULL AND " + BOARD_VISIBLE_M + " " +
            "AND (m.read_roles && string_to_array(?, ',') OR ?)",
            roleCsv(ctx), isSystemAdmin(ctx), postId, ctx.activeCompanyCode(), roleCsv(ctx), isSystemAdmin(ctx)
        );
        if (posts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다.");
        }
        return posts.get(0);
    }
}
