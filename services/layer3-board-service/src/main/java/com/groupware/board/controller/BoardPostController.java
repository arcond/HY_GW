package com.groupware.board.controller;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.model.AuthContext;
import com.groupware.board.entity.BoardPostEntity;
import com.groupware.board.repository.BoardPostRepository;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.List;

/** [사용자용 게시판 컨트롤러] — PostgreSQL RLS + 법인 격리 적용 */
@RestController
@RequestMapping("/api/v1/boards")
public class BoardPostController {
    private final EntityManager em;
    private final TenantRlsHelper rlsHelper;
    private final BoardPostRepository postRepo;

    public BoardPostController(EntityManager em, TenantRlsHelper rlsHelper, BoardPostRepository postRepo) {
        this.em = em; this.rlsHelper = rlsHelper; this.postRepo = postRepo;
    }

    @GetMapping("/{boardId}/posts")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "READ")
    public List<BoardPostEntity> listPosts(AuthContext ctx, @PathVariable Long boardId) {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        return postRepo.findByBoardIdAndCompanyCodeInOrderByIsPinnedDescCreatedAtUtcDesc(
            boardId, List.of("ALL", ctx.activeCompanyCode())
        );
    }

    @PostMapping("/{boardId}/posts")
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_POST", action = "CREATE")
    public BoardPostEntity createPost(AuthContext ctx, @PathVariable Long boardId, @RequestBody BoardPostEntity req) {
        rlsHelper.applyTenantScope(em, ctx.activeCompanyCode());
        req.setBoardId(boardId);
        req.setCompanyCode(ctx.activeCompanyCode());
        req.setDeptId(ctx.activeDeptId());
        req.setAuthorUserId(ctx.userId());
        req.setCreatedAtUtc(Instant.now());
        return postRepo.save(req);
    }
}
