package com.groupware.board.controller;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import com.groupware.board.entity.BoardMasterEntity;
import com.groupware.board.repository.BoardMasterRepository;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;

/** [관리자 전용] 신규 게시판 동적 추가 컨트롤러 */
@RestController
@RequestMapping("/api/v1/admin/boards")
public class AdminBoardController {
    private final BoardMasterRepository boardRepo;
    public AdminBoardController(BoardMasterRepository boardRepo) { this.boardRepo = boardRepo; }

    @PostMapping
    @RequireGroupwareAuthz(resource = "BOARD_MASTER", action = "ADMIN_MANAGE")
    public BoardMasterEntity createBoard(AuthContext ctx, @RequestBody BoardMasterEntity req) {
        req.setCreatedBy(ctx.userId());
        req.setCreatedAtUtc(Instant.now());
        return boardRepo.save(req);
    }
}
