package com.groupware.runtime.portal;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * [조직도] 회사 전체 조직도 (사이드 메뉴 "조직도" 창).
 * - 본사: ERP 동기화 부서·직원 (sync_source = 'ERP'). 시드·데모 사용자는 넣지 않는다.
 * - 해외 사업장: 조직도 보조 명부(infra/db/16_org_directory.sql)의 show_in_chart 부서·구성원 (표시 전용).
 * - 본사 직원의 연락처·순서는 보조 명부에서 이름+부서명이 하나로 맞을 때만 붙인다.
 * - ERP 에도 같은 이름의 최상위 단위(예: 중국(사업장))가 있으면 명부 쪽만 보인다 (ERP 쪽은 거의 비어 있어 두 번 보이지 않게).
 */
@RestController
@RequestMapping("/bff/v1/org")
public class OrgChartController {

    private static final String ERP_DEPTS =
        "SELECT d.dept_id, d.dept_name, d.parent_dept_id FROM erp_departments d " +
        "LEFT JOIN (SELECT dept_name, min(sort_order) AS s FROM org_directory_depts WHERE NOT show_in_chart GROUP BY dept_name) o " +
        "  ON o.dept_name = d.dept_name " +
        "WHERE d.active_yn AND d.sync_source = 'ERP' ORDER BY o.s NULLS LAST, d.dept_id";

    private static final String SITE_DEPTS =
        "SELECT dept_id, dept_name, parent_dept_id FROM org_directory_depts WHERE show_in_chart ORDER BY sort_order";

    private static final String PEOPLE =
        "WITH c AS (SELECT p.full_name, d.dept_name, p.work_email, p.ext_phone, p.mobile_phone, p.sort_order, " +
        "                  count(*) OVER (PARTITION BY p.full_name, d.dept_name) AS n " +
        "             FROM org_directory_people p JOIN org_directory_depts d ON d.dept_id = p.dept_id WHERE NOT d.show_in_chart) " +
        "SELECT u.user_id AS id, a.dept_id, u.full_name AS name, u.position_title AS title, u.erp_emp_no AS emp_no, " +
        "       CASE WHEN u.work_email LIKE '%@erp.invalid' THEN c.work_email ELSE u.work_email END AS email, " +
        "       c.ext_phone AS ext, c.mobile_phone AS mobile, c.sort_order " +
        "  FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
        "  JOIN erp_departments d ON d.dept_id = a.dept_id AND d.active_yn AND d.sync_source = 'ERP' " +
        "  LEFT JOIN c ON c.full_name = u.full_name AND c.dept_name = d.dept_name AND c.n = 1 " +
        " WHERE a.position_role = 'EMPLOYEE' AND u.account_status = 'ACTIVE' AND u.sync_source = 'ERP' " +
        "   AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
        "UNION ALL " +
        "SELECT p.person_id, p.dept_id, p.full_name, p.position_title, NULL, p.work_email, p.ext_phone, p.mobile_phone, p.sort_order " +
        "  FROM org_directory_people p JOIN org_directory_depts d ON d.dept_id = p.dept_id WHERE d.show_in_chart " +
        "ORDER BY sort_order NULLS LAST, name, id";

    private final JdbcTemplate jdbc;

    public OrgChartController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/chart")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "USER_PROFILE", action = "READ")
    public Map<String, Object> chart(AuthContext ctx) {
        List<Map<String, Object>> erp = jdbc.queryForList(ERP_DEPTS);
        List<Map<String, Object>> sites = jdbc.queryForList(SITE_DEPTS);
        Set<Object> siteRoots = new HashSet<>();
        sites.stream().filter(d -> d.get("parent_dept_id") == null).forEach(d -> siteRoots.add(d.get("dept_name")));
        Set<Object> hidden = new HashSet<>();
        erp.stream().filter(d -> d.get("parent_dept_id") == null && siteRoots.contains(d.get("dept_name")))
            .forEach(d -> hidden.add(d.get("dept_id")));
        for (int before = -1; before != hidden.size(); ) { // 숨긴 단위의 하위 부서까지
            before = hidden.size();
            erp.stream().filter(d -> hidden.contains(d.get("parent_dept_id"))).forEach(d -> hidden.add(d.get("dept_id")));
        }
        List<Map<String, Object>> depts = new ArrayList<>(erp.stream().filter(d -> !hidden.contains(d.get("dept_id"))).toList());
        depts.addAll(sites);
        List<Map<String, Object>> people = jdbc.queryForList(PEOPLE).stream()
            .filter(p -> !hidden.contains(Objects.requireNonNull(p.get("dept_id")))).toList();
        return Map.of("departments", depts, "people", people);
    }
}
