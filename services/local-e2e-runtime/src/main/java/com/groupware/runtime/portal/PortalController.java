package com.groupware.runtime.portal;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.TreeSet;

/**
 * [포털 공통 API] 로그인 사용자 정보, 상태 확인
 */
@RestController
@RequestMapping("/bff/v1")
public class PortalController {

    private final JdbcTemplate jdbc;

    public PortalController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 로그인 사용자 정보 (서버가 계산한 법인/역할/접속망). 프론트는 이 값으로만 UI를 구성한다. */
    @GetMapping("/me")
    @RequireGroupwareAuthz(resource = "USER_PROFILE", action = "READ") // 활성 법인 격리 사전 검사
    public Map<String, Object> me(AuthContext ctx, CsrfToken csrfToken) {
        if (csrfToken != null) csrfToken.getToken(); // XSRF-TOKEN 쿠키 발급 보장
        return Map.of(
            "userId", ctx.userId(),
            "activeCompany", ctx.activeCompanyCode(),
            "allowedCompanies", new TreeSet<>(ctx.allowedCompanies()),
            "deptId", ctx.activeDeptId(),
            "roles", new TreeSet<>(ctx.roles()),
            "employmentType", ctx.employmentType(),
            "internalNetwork", ctx.internalNetwork()
        );
    }

    /** 상태 확인 (인증 불필요, 업무 데이터 미포함) */
    @GetMapping("/health")
    public Map<String, Object> health() {
        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "UP", "db", one != null && one == 1 ? "POSTGRES_CONNECTED" : "ERROR", "utc", Instant.now().toString());
    }
}
