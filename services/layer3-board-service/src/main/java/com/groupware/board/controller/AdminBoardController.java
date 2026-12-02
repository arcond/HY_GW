package com.groupware.board.controller;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.db.TenantRlsHelper;
import com.groupware.authz.engine.PolicyEvaluator;
import com.groupware.authz.model.AuthContext;
import com.groupware.authz.model.AuthzDecision;
import com.groupware.board.entity.BoardMasterEntity;
import com.groupware.board.repository.BoardMasterRepository;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;

/** [관리자 전용] 신규 게시판 동적 추가 컨트롤러 */
@RestController
@RequestMapping("/api/v1/admin/boards")
public class AdminBoardController {
    private final BoardMasterRepository boardRepo;
    private final PolicyEvaluator policyEvaluator;
    private final TenantRlsHelper rlsHelper;
    private final EntityManager em;

    public AdminBoardController(BoardMasterRepository boardRepo, PolicyEvaluator policyEvaluator,
                                TenantRlsHelper rlsHelper, EntityManager em) {
        this.boardRepo = boardRepo;
        this.policyEvaluator = policyEvaluator;
        this.rlsHelper = rlsHelper;
        this.em = em;
    }

    @PostMapping
    @Transactional
    @RequireGroupwareAuthz(resource = "BOARD_MASTER", action = "ADMIN_MANAGE")
    public BoardMasterEntity createBoard(AuthContext ctx, @RequestBody BoardMasterEntity req) {
        rlsHelper.applyTenantScope(em, ctx);
        String company = req.getCompanyCode() == null
            ? ctx.activeCompanyCode()
            : req.getCompanyCode().trim().toUpperCase(Locale.ROOT);
        // 활성 법인 게시판만 생성 가능, 전사(ALL) 게시판은 SYSTEM_ADMIN만
        AuthzDecision decision = policyEvaluator.evaluate(ctx, "BOARD_MASTER", "ADMIN_MANAGE", Map.of("company_code", company));
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, decision.message());
        }
        req.setBoardId(null); // 기존 게시판 덮어쓰기(merge) 방지
        req.setCompanyCode(company);
        req.setCreatedBy(ctx.userId());
        req.setCreatedAtUtc(Instant.now());
        return boardRepo.save(req);
    }
}
