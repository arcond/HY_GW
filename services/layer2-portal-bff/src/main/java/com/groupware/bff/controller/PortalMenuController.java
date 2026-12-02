package com.groupware.bff.controller;

import org.springframework.web.bind.annotation.*;
import java.util.*;

/**
 * [2계층 BFF 메뉴 권한 통제]
 * 사용자 역할(Role)과 활성 법인(company_code)에 따라 포털 좌측 메뉴를 서버 측에서 필터링합니다.
 */
@RestController
@RequestMapping("/bff/v1/portal")
public class PortalMenuController {

    public record MenuItem(String id, String label, String path, boolean adminOnly) {}

    @GetMapping("/menus")
    public Map<String, Object> getMenus(
        @RequestHeader(value = "X-User-Roles", defaultValue = "EMPLOYEE") String rolesHeader,
        @RequestHeader(value = "X-Active-Company", defaultValue = "KR") String activeCompany
    ) {
        List<String> roles = List.of(rolesHeader.split(","));
        boolean isAdmin = roles.contains("SYSTEM_ADMIN") || roles.contains("HR_ADMIN");

        List<MenuItem> menus = new ArrayList<>();
        menus.add(new MenuItem("approval", "전자결재", "/approvals", false));
        menus.add(new MenuItem("mail", "이메일 (M365)", "/mail", false));
        menus.add(new MenuItem("board", "게시판", "/boards", false));
        if (isAdmin) {
            menus.add(new MenuItem("admin-approval", "관리자: 결재양식·규칙 추가", "/admin/approval-forms", true));
            menus.add(new MenuItem("admin-board", "관리자: 게시판 추가", "/admin/boards", true));
        }
        return Map.of("activeCompany", activeCompany, "roles", roles, "menus", menus);
    }
}
