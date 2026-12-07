package com.groupware.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [ERP 직원·부서 동기화 통합 테스트] infra/db/11_erp_directory_sync.sql 의 gw_sync_erp_directory 를
 * 실제 PostgreSQL 16 에서 검증한다. 상태를 공유하므로 순서대로 실행된다. 값은 모두 합성 데이터.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ErpDirectorySyncIT {

    /** 테스트 전용 값 (실제 비밀번호 아님) */
    private static final String APP_DB_PASSWORD = "gw_app_test_only";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = initScripts(new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("groupware")
        .withEnv("GW_APP_DB_PASSWORD", APP_DB_PASSWORD)
        .withEnv("TZ", "UTC"));

    private static PostgreSQLContainer<?> initScripts(PostgreSQLContainer<?> c) {
        Path dir = Path.of("../../infra/db").toAbsolutePath().normalize();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(f -> f.toString().endsWith(".sql") || f.toString().endsWith(".sh"))
                .forEach(f -> c.withCopyFileToContainer(MountableFile.forHostPath(f, 0755),
                    "/docker-entrypoint-initdb.d/" + f.getFileName()));
        } catch (Exception e) {
            throw new IllegalStateException("infra/db 초기화 스크립트를 찾을 수 없습니다: " + dir, e);
        }
        return c;
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", () -> "gw_app");
        r.add("spring.datasource.password", () -> APP_DB_PASSWORD);
        r.add("spring.security.oauth2.client.registration.keycloak.client-secret", () -> "test-only");
        r.add("spring.mail.host", () -> "127.0.0.1");
        r.add("spring.mail.port", () -> "9");
        r.add("groupware.mailpit.api-url", () -> "http://127.0.0.1:9/api/v1");
        r.add("groupware.security.internal-networks", () -> "10.0.0.0/8");
        Path boardFiles;
        try {
            boardFiles = Files.createTempDirectory("gw-board-files-erp-it");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        r.add("groupware.storage.board-files-root", boardFiles::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;

    /** 동기화 전 시드 상태 (3번 테스트에서 비교) */
    private static String seedBefore;

    private static final String SEED_QUERY =
        "SELECT coalesce(string_agg(user_id||'|'||dept_id||'|'||position_role||'|'||is_primary||'|'||coalesce(valid_to_utc::text,'-'), ',' ORDER BY user_id, dept_id, position_role), '') " +
        "FROM user_dept_assignments WHERE user_id IN ('admin.kr','staff.kr','ceo.kr','staff.vn') " +
        "UNION ALL SELECT coalesce(string_agg(dept_id||'|'||company_code||'|'||dept_name||'|'||coalesce(parent_dept_id,'-')||'|'||active_yn, ',' ORDER BY dept_id), '') " +
        "FROM erp_departments WHERE dept_id LIKE 'DEPT-%'";

    // ---------------------------------------------------------------- 스냅샷 도우미

    private static Map<String, Object> dept(String id, String parent) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("name", id + " name");
        m.put("parent", parent);
        return m;
    }

    private static Map<String, Object> usr(String id, String dept) {
        return Map.of("id", id, "name", id + " name", "email", id + "@erp.invalid", "dept", dept);
    }

    private static final List<Object> DEPTS = List.of(dept("ERP-ROOT", null), dept("ERP-A", "ERP-ROOT"), dept("ERP-A1", "ERP-A"));
    private static final List<Object> ROLES = List.of(
        Map.of("user", "E200", "dept", "ERP-A", "role", "DEPT_HEAD"),
        Map.of("user", "E900", "dept", "ERP-ROOT", "role", "ENTITY_HEAD"));
    private static final Map<String, Object> E100 = usr("E100", "ERP-A1");
    private static final Map<String, Object> E200 = usr("E200", "ERP-A");
    private static final Map<String, Object> E900 = usr("E900", "ERP-ROOT");

    @SafeVarargs
    private String snapshot(Map<String, Object>... users) throws Exception {
        return om.writeValueAsString(Map.of("company", "KR", "departments", DEPTS, "users", List.of(users), "roles", ROLES));
    }

    private String fullSnapshot() throws Exception {
        return snapshot(E100, E200, E900);
    }

    // ---------------------------------------------------------------- DB 도우미

    private static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private JsonNode sync(String snapshot) throws Exception {
        try (Connection c = ownerConnection(); PreparedStatement ps = c.prepareStatement("SELECT gw_sync_erp_directory(?::jsonb)")) {
            ps.setString(1, snapshot);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return om.readTree(rs.getString(1));
            }
        }
    }

    private JsonNode sync(String snapshot, double minKeep) throws Exception {
        try (Connection c = ownerConnection(); PreparedStatement ps = c.prepareStatement("SELECT gw_sync_erp_directory(?::jsonb, ?::numeric)")) {
            ps.setString(1, snapshot);
            ps.setDouble(2, minKeep);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return om.readTree(rs.getString(1));
            }
        }
    }

    private static List<String> rows(String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = ownerConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private static String one(String sql) throws SQLException {
        List<String> r = rows(sql);
        return r.isEmpty() ? null : r.get(0);
    }

    private static void exec(String sql) throws SQLException {
        try (Connection c = ownerConnection(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static String validTo(String user, String dept, String role) throws SQLException {
        return one("SELECT coalesce(valid_to_utc::text, 'NULL') FROM user_dept_assignments WHERE user_id = '" + user +
            "' AND dept_id = '" + dept + "' AND position_role = '" + role + "'");
    }

    // ---------------------------------------------------------------- BFF 도우미

    private static RequestPostProcessor user(String userId, String... idpRoles) {
        return oauth2Login().attributes(a -> {
            a.put("sub", userId);
            a.put("preferred_username", userId);
            a.put("roles", List.of(idpRoles));
        });
    }

    private JsonNode json(MockHttpServletRequestBuilder req, int expected) throws Exception {
        String body = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? om.nullNode() : om.readTree(body);
    }

    /** E100 이 CAPEX_APPROVAL 을 기안하고 계산된 결재자 목록을 돌려준다 */
    private List<String> draftCapexApprovers() throws Exception {
        RequestPostProcessor e100 = user("E100", "EMPLOYEE");
        long capexId = 0;
        for (JsonNode f : json(get("/bff/v1/approvals/forms").with(e100), 200)) {
            if ("CAPEX_APPROVAL".equals(f.get("form_code").asText())) capexId = f.get("form_id").asLong();
        }
        assertThat(capexId).isPositive();
        long docId = json(post("/bff/v1/approvals/documents").with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(om.writeValueAsString(Map.of("formId", capexId, "title", "capex", "content", "c", "securityLevel", "CONFIDENTIAL")))
            .with(e100), 200).get("docId").asLong();
        for (JsonNode d : json(get("/bff/v1/approvals/documents").with(e100), 200)) {
            if (d.get("doc_id").asLong() == docId) {
                List<String> out = new ArrayList<>();
                d.get("steps").forEach(s -> out.add(s.get("approver_user_id").asText()));
                return out;
            }
        }
        throw new AssertionError("문서 없음: " + docId);
    }

    // ---------------------------------------------------------------- 테스트

    @Test @Order(1)
    void 첫_동기화는_부서계층_직원_역할을_만든다() throws Exception {
        seedBefore = String.join("\n", rows(SEED_QUERY));
        assertThat(seedBefore).contains("admin.kr|DEPT-KR-IT|DEPT_HEAD");

        JsonNode r = sync(fullSnapshot());
        assertThat(r.get("users_active").asInt()).isEqualTo(3);
        assertThat(r.get("dept_heads").asInt()).isEqualTo(1);
        assertThat(r.get("entity_heads").asInt()).isEqualTo(1);
        assertThat(r.get("departments").asInt()).isEqualTo(3);
        assertThat(r.get("users_retired").asInt()).isZero();

        assertThat(one("SELECT coalesce(parent_dept_id, 'NULL') FROM erp_departments WHERE dept_id = 'ERP-ROOT'")).isEqualTo("NULL");
        assertThat(one("SELECT parent_dept_id FROM erp_departments WHERE dept_id = 'ERP-A'")).isEqualTo("ERP-ROOT");
        assertThat(one("SELECT parent_dept_id FROM erp_departments WHERE dept_id = 'ERP-A1'")).isEqualTo("ERP-A");
        assertThat(one("SELECT count(*) FROM erp_users WHERE sync_source = 'ERP' AND account_status = 'ACTIVE'")).isEqualTo("3");
    }

    @Test @Order(2)
    void 결재선은_동기화된_조직에서_부서장을_상위부서로_올라가_찾는다() throws Exception {
        // ERP-A1 에는 부서장이 없어 ERP-A 의 E200 이 1단계. 법인장은 법인 전체에서 찾는다.
        // 시드 ceo.kr(ENTITY_HEAD, is_primary=TRUE)이 E900(is_primary=FALSE)보다 우선하므로 먼저 그 사실을 고정한다.
        assertThat(draftCapexApprovers()).containsExactly("E200", "ceo.kr");

        // 시드 법인장 배정을 잠시 만료시키면 동기화된 E900 이 선택된다 (끝나면 원복)
        exec("UPDATE user_dept_assignments SET valid_to_utc = NOW() - interval '1 second' WHERE user_id = 'ceo.kr' AND position_role = 'ENTITY_HEAD'");
        try {
            assertThat(draftCapexApprovers()).containsExactly("E200", "E900");
        } finally {
            exec("UPDATE user_dept_assignments SET valid_to_utc = NULL WHERE user_id = 'ceo.kr' AND position_role = 'ENTITY_HEAD'");
        }
    }

    @Test @Order(3)
    void 시드_사용자_배정_부서는_동기화로_바뀌지_않는다() throws Exception {
        assertThat(String.join("\n", rows(SEED_QUERY))).isEqualTo(seedBefore);
        assertThat(one("SELECT count(*) FROM erp_users WHERE user_id IN ('admin.kr','staff.kr','ceo.kr') AND account_status = 'ACTIVE' AND sync_source IS NULL"))
            .isEqualTo("3");
    }

    @Test @Order(4)
    void 같은_스냅샷_재동기화는_변경이_없다() throws Exception {
        JsonNode r = sync(fullSnapshot());
        assertThat(r.get("assignments_changed").asInt()).isZero();
        assertThat(r.get("assignments_ended").asInt()).isZero();
        assertThat(r.get("users_retired").asInt()).isZero();
    }

    @Test @Order(5)
    void REMOVE_보정은_자동역할을_끝내고_삭제하면_되살린다() throws Exception {
        exec("INSERT INTO erp_role_overrides (user_id, company_code, dept_id, position_role, action) VALUES ('E200', 'KR', 'ERP-A', 'DEPT_HEAD', 'REMOVE')");
        JsonNode r = sync(fullSnapshot());
        assertThat(r.get("dept_heads").asInt()).isZero();
        assertThat(validTo("E200", "ERP-A", "DEPT_HEAD")).isNotEqualTo("NULL");
        assertThat(validTo("E200", "ERP-A", "EMPLOYEE")).isEqualTo("NULL");

        exec("DELETE FROM erp_role_overrides WHERE user_id = 'E200'");
        sync(fullSnapshot());
        assertThat(validTo("E200", "ERP-A", "DEPT_HEAD")).isEqualTo("NULL");
    }

    @Test @Order(6)
    void 스냅샷에서_빠진_직원은_퇴직처리되고_배정이_끝난다() throws Exception {
        JsonNode r = sync(snapshot(E200, E900), 0);
        assertThat(r.get("users_retired").asInt()).isEqualTo(1);
        assertThat(one("SELECT account_status FROM erp_users WHERE user_id = 'E100'")).isEqualTo("RETIRED");
        assertThat(one("SELECT count(*) FROM user_dept_assignments WHERE user_id = 'E100' AND valid_to_utc IS NULL")).isEqualTo("0");
        assertThat(one("SELECT count(*) FROM user_dept_assignments WHERE user_id = 'E100'")).isEqualTo("1"); // 지우지 않고 보존
    }

    @Test @Order(7)
    void 가드는_빈_스냅샷_급감_시드ID_충돌을_막는다() throws Exception {
        String empty = om.writeValueAsString(Map.of("company", "KR", "departments", DEPTS, "users", List.of(), "roles", List.of()));
        assertThatThrownBy(() -> sync(empty)).isInstanceOf(SQLException.class);

        // 현재 재직 2명(E200, E900) → 1명: 기본 70% 기준 미달
        assertThatThrownBy(() -> sync(snapshot(E200))).isInstanceOf(SQLException.class);
        assertThat(one("SELECT account_status FROM erp_users WHERE user_id = 'E900'")).isEqualTo("ACTIVE"); // 롤백 확인

        assertThatThrownBy(() -> sync(snapshot(E200, E900, usr("staff.kr", "ERP-A")))).isInstanceOf(SQLException.class);
        assertThat(one("SELECT sync_source IS NULL FROM erp_users WHERE user_id = 'staff.kr'")).isEqualTo("t");
    }

    @Test @Order(8)
    void 앱_계정_gw_app_은_함수를_실행할_수_없다() throws Exception {
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "gw_app", APP_DB_PASSWORD);
             PreparedStatement ps = c.prepareStatement("SELECT gw_sync_erp_directory(?::jsonb)")) {
            ps.setString(1, fullSnapshot());
            assertThatThrownBy(ps::executeQuery).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
        }
    }

    @Test @Order(9)
    void 조직도는_명부가_기준이고_가져온_뒤_새로_생긴_ERP_직원만_더한다() throws Exception {
        // 지금 ERP: E200(ERP-A), E900(ERP-ROOT) 재직, E100 퇴직. 명부에는 E200 과 명부에만 있는 두 사람.
        String dir = om.writeValueAsString(Map.of(
            "departments", List.of(
                Map.of("id", "CSV-1", "name", "ERP-ROOT name", "order", 0),
                Map.of("id", "CSV-2", "parent", "CSV-1", "name", "ERP-A name", "order", 1),
                Map.of("id", "CSV-9", "name", "해외(사업장)", "order", 2)),
            "people", List.of(
                Map.of("id", "CSV-p1", "dept", "CSV-2", "name", "E200 name", "ext", "1234", "order", 5),
                Map.of("id", "CSV-p3", "dept", "CSV-1", "name", "명부만 회장", "title", "회장", "order", 1),
                Map.of("id", "CSV-p9", "dept", "CSV-9", "name", "해외 직원", "title", "Staff", "mobile", "+00-1", "order", 9))));
        try (Connection c = ownerConnection(); PreparedStatement ps = c.prepareStatement("SELECT gw_import_org_directory(?::jsonb)")) {
            ps.setString(1, dir);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertThat(om.readTree(rs.getString(1)).get("erp_baseline").asInt()).isEqualTo(3); // E100·E200·E900
            }
        }
        // 가져온 뒤 ERP 동기화로 들어온 신규 직원: ERP-A1(명부에 없는 이름) → 상위 ERP-A = 명부 CSV-2
        exec("INSERT INTO erp_users (user_id, erp_emp_no, primary_company, full_name, work_email, account_status, sync_source) " +
             "VALUES ('E300', 'E300', 'KR', 'E300 name', 'E300@erp.invalid', 'ACTIVE', 'ERP')");
        exec("INSERT INTO user_dept_assignments (user_id, company_code, dept_id, position_role, is_primary) VALUES ('E300', 'KR', 'ERP-A1', 'EMPLOYEE', TRUE)");

        JsonNode chart = json(get("/bff/v1/org/chart").with(user("E200", "EMPLOYEE")), 200);
        List<String> depts = new ArrayList<>();
        chart.get("departments").forEach(d -> depts.add(d.get("dept_id").asText()));
        assertThat(depts).containsExactly("CSV-1", "CSV-2", "CSV-9"); // ERP 부서·시드 부서는 나오지 않는다

        List<String> ids = new ArrayList<>();
        Map<String, JsonNode> people = new HashMap<>();
        chart.get("people").forEach(p -> { ids.add(p.get("id").asText()); people.put(p.get("id").asText(), p); });
        // 명부 순서대로, 신규 ERP 직원은 끝에. E900 은 가져올 때 ERP 에 있었고 명부에 없어 빠진다.
        assertThat(ids).containsExactly("CSV-p3", "CSV-p1", "CSV-p9", "E300");
        assertThat(people.get("CSV-p1").get("emp_no").asText()).isEqualTo("E200"); // 이름+부서로 ERP 와 맞음
        assertThat(people.get("CSV-p1").get("ext").asText()).isEqualTo("1234");
        assertThat(people.get("CSV-p1").get("email").isNull()).isTrue(); // ERP 주소가 자리표시라 붙이지 않음
        assertThat(people.get("CSV-p3").get("emp_no").isNull()).isTrue();
        assertThat(people.get("E300").get("dept_id").asText()).isEqualTo("CSV-2");
        assertThat(people.get("E300").get("email").isNull()).isTrue();

        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "gw_app", APP_DB_PASSWORD);
             PreparedStatement ps = c.prepareStatement("SELECT gw_import_org_directory(?::jsonb)")) {
            ps.setString(1, dir);
            assertThatThrownBy(ps::executeQuery).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
        }
    }
}
