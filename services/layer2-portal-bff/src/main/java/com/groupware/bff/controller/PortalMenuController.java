package com.groupware.bff.controller;

import com.groupware.authz.model.AuthContext;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/**
 * [2계층 BFF 메뉴 권한 통제]
 * 검증된 AuthContext(역할·활성 법인)에 따라 포털 좌측 메뉴를 서버 측에서 필터링합니다.
 * 클라이언트가 보낸 X-User-Roles 등의 헤더는 사용하지 않습니다.
 */
@RestController
@RequestMapping("/bff/v1/portal")
public class PortalMenuController {

    public record MenuItem(String id, String label, String path, boolean adminOnly) {}

    @GetMapping("/menus")
    public Map<String, Object> getMenus(AuthContext ctx) {
        boolean isAdmin = ctx.hasAnyRole(List.of("SYSTEM_ADMIN", "HR_ADMIN"));

        List<MenuItem> menus = new ArrayList<>();
        menus.add(new MenuItem("approval", "전자결재", "/approvals", false));
        menus.add(new MenuItem("mail", "이메일 (M365)", "/mail", false));
        menus.add(new MenuItem("board", "게시판", "/boards", false));
        if (isAdmin) {
            menus.add(new MenuItem("admin-approval", "관리자: 결재양식·규칙 추가", "/admin/approval-forms", true));
            menus.add(new MenuItem("admin-board", "관리자: 게시판 추가", "/admin/boards", true));
        }
        return Map.of("activeCompany", ctx.activeCompanyCode(), "roles", new TreeSet<>(ctx.roles()), "menus", menus);
    }
}
