package com.groupware.authz.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * erp_users / user_dept_assignments 기반 사용자 디렉터리.
 * - DataSource가 없는 서비스에서는 사용할 수 없으며, 이때는 인증을 거부한다 (fail-closed).
 * - 겸직은 유효기간(valid_from_utc ~ valid_to_utc) 안의 배정만 인정한다.
 */
@Component
public class JdbcUserDirectory implements UserDirectory {

    private final ObjectProvider<JdbcTemplate> jdbcProvider;

    public JdbcUserDirectory(ObjectProvider<JdbcTemplate> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    @Override
    public Optional<UserProfile> findActiveUser(String userId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "사용자 디렉터리(ERP SSOT)가 구성되지 않은 서비스입니다.");
        }

        List<Map<String, Object>> users = jdbc.queryForList(
            "SELECT user_id, erp_emp_no, primary_company, employment_type FROM erp_users " +
            "WHERE user_id = ? AND account_status = 'ACTIVE'",
            userId
        );
        if (users.isEmpty()) return Optional.empty();
        Map<String, Object> u = users.get(0);
        String primaryCompany = String.valueOf(u.get("primary_company"));

        List<Map<String, Object>> assignments = jdbc.queryForList(
            "SELECT a.company_code, a.dept_id, a.position_role, a.is_primary " +
            "FROM user_dept_assignments a JOIN erp_departments d ON d.dept_id = a.dept_id AND d.active_yn = TRUE " +
            "WHERE a.user_id = ? AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
            "ORDER BY a.is_primary DESC, a.assignment_id ASC",
            userId
        );

        Set<String> companies = new LinkedHashSet<>();
        companies.add(primaryCompany);
        Map<String, String> deptByCompany = new HashMap<>();
        Map<String, Set<String>> rolesByCompany = new HashMap<>();
        for (Map<String, Object> a : assignments) {
            String company = String.valueOf(a.get("company_code"));
            companies.add(company);
            deptByCompany.putIfAbsent(company, String.valueOf(a.get("dept_id")));
            rolesByCompany.computeIfAbsent(company, k -> new HashSet<>()).add(String.valueOf(a.get("position_role")));
        }

        return Optional.of(new UserProfile(
            String.valueOf(u.get("user_id")),
            String.valueOf(u.get("erp_emp_no")),
            primaryCompany,
            String.valueOf(u.get("employment_type")),
            Collections.unmodifiableSet(companies),
            Collections.unmodifiableMap(deptByCompany),
            Collections.unmodifiableMap(rolesByCompany)
        ));
    }
}
