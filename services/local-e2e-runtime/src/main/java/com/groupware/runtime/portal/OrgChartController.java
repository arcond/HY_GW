package com.groupware.runtime.portal;

import com.groupware.authz.annotation.RequireGroupwareAuthz;
import com.groupware.authz.model.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * [조직도] 회사 전체 조직도 (사이드 메뉴 "조직도" 창).
 * - 기준: 조직도 명부(infra/db/16_org_directory.sql, 기존 그룹웨어 CSV)의 부서·사람 전부. 표시 전용.
 * - 명부 사람과 ERP 재직자가 이름+부서명으로 하나씩 맞으면 사번(과 명부에 없는 이메일)을 붙인다.
 * - 명부를 가져온 뒤 ERP 동기화로 새로 생긴 재직자는 ERP 부서(없으면 상위 부서)와 이름이 같은 명부 부서에 더한다.
 *   가져올 때 이미 ERP 에 있던 사람은 명부에 없으면 보이지 않는다 (ERP 에 그만둔 사람이 남아 있을 수 있음).
 */
@RestController
@RequestMapping("/bff/v1/org")
public class OrgChartController {

    private static final String DEPTS =
        "SELECT dept_id, dept_name, parent_dept_id FROM org_directory_depts ORDER BY sort_order";

    /** ERP 재직자의 소속 부서 (EMPLOYEE 배정) */
    private static final String ERP_MEMBERS =
        "SELECT u.user_id, u.full_name, u.position_title, u.erp_emp_no, u.work_email, d.dept_id, d.dept_name " +
        "  FROM erp_users u JOIN user_dept_assignments a ON a.user_id = u.user_id AND a.position_role = 'EMPLOYEE' " +
        "   AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
        "  JOIN erp_departments d ON d.dept_id = a.dept_id " +
        " WHERE u.sync_source = 'ERP' AND u.account_status = 'ACTIVE'";

    private static final String DIRECTORY_PEOPLE =
        "WITH e AS (SELECT m.*, count(*) OVER (PARTITION BY m.full_name, m.dept_name) AS n FROM (" + ERP_MEMBERS + ") m), " +
        "     c AS (SELECT p.*, d.dept_name, count(*) OVER (PARTITION BY p.full_name, d.dept_name) AS n " +
        "             FROM org_directory_people p JOIN org_directory_depts d ON d.dept_id = p.dept_id) " +
        "SELECT c.person_id AS id, c.dept_id, c.full_name AS name, c.position_title AS title, e.erp_emp_no AS emp_no, " +
        "       COALESCE(c.work_email, CASE WHEN e.work_email NOT LIKE '%@erp.invalid' THEN e.work_email END) AS email, " +
        "       c.ext_phone AS ext, c.mobile_phone AS mobile " +
        "  FROM c LEFT JOIN e ON e.full_name = c.full_name AND e.dept_name = c.dept_name AND e.n = 1 AND c.n = 1 " +
        " ORDER BY c.sort_order";

    /** 신규 ERP 재직자: ERP 부서에서 위로 올라가며 이름이 같은 첫 명부 부서에 놓는다 */
    private static final String NEW_ERP_PEOPLE =
        "WITH RECURSIVE up AS (" +
        "    SELECT m.user_id, m.dept_id, m.dept_name, 0 AS lvl FROM (" + ERP_MEMBERS + ") m " +
        "     WHERE m.user_id NOT IN (SELECT user_id FROM org_directory_erp_baseline) " +
        "       AND EXISTS (SELECT 1 FROM org_directory_erp_baseline) " + // 기준을 남기기 전(명부 가져오기 전)에는 아무도 신규가 아니다
        "    UNION ALL " +
        "    SELECT up.user_id, p.dept_id, p.dept_name, up.lvl + 1 FROM up " +
        "      JOIN erp_departments c ON c.dept_id = up.dept_id JOIN erp_departments p ON p.dept_id = c.parent_dept_id " +
        "     WHERE up.lvl < 20) " +
        "SELECT * FROM (" +
        "  SELECT DISTINCT ON (u.user_id) u.user_id AS id, od.dept_id, u.full_name AS name, u.position_title AS title, " +
        "         u.erp_emp_no AS emp_no, CASE WHEN u.work_email NOT LIKE '%@erp.invalid' THEN u.work_email END AS email, " +
        "         NULL AS ext, NULL AS mobile " +
        "    FROM up JOIN erp_users u ON u.user_id = up.user_id JOIN org_directory_depts od ON od.dept_name = up.dept_name " +
        "   ORDER BY u.user_id, up.lvl, od.sort_order) x " +
        "ORDER BY name, id";

    private final JdbcTemplate jdbc;

    public OrgChartController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/chart")
    @Transactional(readOnly = true)
    @RequireGroupwareAuthz(resource = "USER_PROFILE", action = "READ")
    public Map<String, Object> chart(AuthContext ctx) {
        List<Map<String, Object>> people = new ArrayList<>(jdbc.queryForList(DIRECTORY_PEOPLE));
        people.addAll(jdbc.queryForList(NEW_ERP_PEOPLE));
        return Map.of("departments", jdbc.queryForList(DEPTS), "people", people);
    }
}
