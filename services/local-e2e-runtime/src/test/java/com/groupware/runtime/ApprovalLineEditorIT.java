package com.groupware.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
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
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [결재선 편집 통합 테스트] 기안자가 보낸 편집 결재선(line, agreementMode), 병렬 합의, 양식 기본 결재선 관리, 나의 결재선.
 * 컨테이너 구성은 SecurityRegressionIT 와 같다. KR 시드 사용자가 3명뿐이라 합성 사용자(kr.a1, kr.a2, kr.g1)를 추가한다.
 *
 * 실행: ./gradlew :services:local-e2e-runtime:test  (Docker 필요)
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ApprovalLineEditorIT {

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
            boardFiles = Files.createTempDirectory("gw-board-files-it");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        r.add("groupware.storage.board-files-root", boardFiles::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;

    /** 합성 KR 사용자: 결재선 편집 테스트용 (실제 사람 아님) */
    @BeforeAll
    static void seedSyntheticUsers() throws SQLException {
        try (Connection c = ownerConnection(); Statement st = c.createStatement()) {
            for (String id : List.of("kr.a1", "kr.a2", "kr.g1")) {
                st.executeUpdate("INSERT INTO erp_users (user_id, erp_emp_no, primary_company, full_name, work_email, employment_type, account_status) " +
                    "VALUES ('" + id + "', 'ERP-SYN-" + id + "', 'KR', 'Synthetic " + id + "', '" + id + "@company.local', 'REGULAR', 'ACTIVE') " +
                    "ON CONFLICT DO NOTHING");
                st.executeUpdate("INSERT INTO user_dept_assignments (user_id, company_code, dept_id, position_role, is_primary, valid_from_utc) " +
                    "VALUES ('" + id + "', 'KR', 'DEPT-KR-IT', 'EMPLOYEE', TRUE, NOW() - INTERVAL '1 day') ON CONFLICT DO NOTHING");
            }
            // 양식 기본 결재선 관리 테스트 전용 KR 양식 (시드 양식은 건드리지 않는다)
            st.executeUpdate("INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by) " +
                "VALUES (1, 'KR', 'KR_TPL_TEST', '기본 결재선 테스트', 'STANDARD', '{\"fields\":[\"title\",\"content\"]}', '[{\"role\":\"DEPT_HEAD\"}]', 'INTERNAL', 'SYSTEM') ON CONFLICT DO NOTHING");
        }
    }

    // ---------------------------------------------------------------- 헬퍼

    private static RequestPostProcessor user(String userId, String... idpRoles) {
        return oauth2Login().attributes(a -> {
            a.put("sub", userId);
            a.put("preferred_username", userId);
            a.put("roles", List.of(idpRoles));
        });
    }

    private static RequestPostProcessor internal(RequestPostProcessor login) {
        return req -> {
            req.setRemoteAddr("10.1.2.3");
            return login.postProcessRequest(req);
        };
    }

    private static RequestPostProcessor staffKr() { return user("staff.kr", "EMPLOYEE"); }
    private static RequestPostProcessor ceoKr() { return user("ceo.kr", "EMPLOYEE"); }
    private static RequestPostProcessor adminKr() { return user("admin.kr", "EMPLOYEE", "SYSTEM_ADMIN"); }
    private static RequestPostProcessor a1() { return user("kr.a1", "EMPLOYEE"); }
    private static RequestPostProcessor a2() { return user("kr.a2", "EMPLOYEE"); }

    private MockHttpServletRequestBuilder postJson(String path, Object body) throws Exception {
        return post("/bff/v1" + path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body));
    }

    private MockHttpServletRequestBuilder putJson(String path, Object body) throws Exception {
        return put("/bff/v1" + path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body));
    }

    private JsonNode json(MockHttpServletRequestBuilder req, int expectedStatus) throws Exception {
        String body = mvc.perform(req).andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? om.nullNode() : om.readTree(body);
    }

    private JsonNode box(String box, RequestPostProcessor who) throws Exception {
        return json(get("/bff/v1/approvals/documents").param("box", box).with(who), 200);
    }

    private JsonNode decide(long docId, String type, RequestPostProcessor who, int expected) throws Exception {
        // 반려·반대는 사유가 필요하다
        Map<String, Object> body = "REJECT".equals(type) ? Map.of("decisionType", type, "comment", "사유") : Map.of("decisionType", type);
        return json(postJson("/approvals/documents/" + docId + "/decision", body).with(internal(who)), expected);
    }

    private static Map<String, String> e(String type, String userId) {
        return Map.of("type", type, "userId", userId);
    }

    private long leaveId() throws Exception {
        return formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
    }

    /** staff.kr 가 LEAVE_REQ 를 편집 결재선으로 상신하고 docId 를 반환 */
    private long submit(List<Map<String, String>> line, String mode) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("formId", leaveId());
        body.put("title", "line-doc");
        body.put("line", line);
        if (mode != null) body.put("agreementMode", mode);
        return json(postJson("/approvals/documents", body).with(staffKr()), 200).get("docId").asLong();
    }

    private int submitStatus(Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(extra);
        body.put("formId", leaveId());
        body.put("title", "bad-line");
        return mvc.perform(postJson("/approvals/documents", body).with(staffKr())).andReturn().getResponse().getStatus();
    }

    private JsonNode myDoc(long docId) throws Exception {
        return findDoc(box("DRAFTED", staffKr()), docId);
    }

    private static boolean contains(JsonNode docs, long docId) {
        for (JsonNode d : docs) if (d.get("doc_id").asLong() == docId) return true;
        return false;
    }

    private static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static long formId(JsonNode forms, String code) {
        for (JsonNode f : forms) if (code.equals(f.get("form_code").asText())) return f.get("form_id").asLong();
        throw new AssertionError("양식 없음: " + code);
    }

    private static JsonNode findDoc(JsonNode docs, long docId) {
        for (JsonNode d : docs) if (d.get("doc_id").asLong() == docId) return d;
        throw new AssertionError("문서 없음: " + docId);
    }

    // ---------------------------------------------------------------- 1. 순차 혼합 결재선

    @Test @Order(1)
    void 편집_결재선은_결재_합의_결재_순서대로_저장되고_순서대로_완료된다() throws Exception {
        long docId = submit(List.of(e("APPROVAL", "admin.kr"), e("AGREEMENT", "kr.a1"), e("APPROVAL", "ceo.kr")), null);
        JsonNode steps = myDoc(docId).get("steps");
        assertThat(steps).hasSize(3);
        String[] users = {"admin.kr", "kr.a1", "ceo.kr"};
        String[] types = {"APPROVAL", "AGREEMENT", "APPROVAL"};
        for (int i = 0; i < 3; i++) {
            assertThat(steps.get(i).get("step_order").asInt()).isEqualTo(i + 1);
            assertThat(steps.get(i).get("approver_user_id").asText()).isEqualTo(users[i]);
            assertThat(steps.get(i).get("step_type").asText()).isEqualTo(types[i]);
        }

        // 순서가 아닌 사람은 처리 불가
        decide(docId, "APPROVE", ceoKr(), 403);
        decide(docId, "APPROVE", a1(), 403);

        decide(docId, "APPROVE", adminKr(), 200);
        decide(docId, "APPROVE", ceoKr(), 403);
        assertThat(decide(docId, "APPROVE", a1(), 200).get("stepStatus").asText()).isEqualTo("AGREED");
        assertThat(decide(docId, "APPROVE", ceoKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        JsonNode done = myDoc(docId);
        assertThat(done.get("status").asText()).isEqualTo("APPROVED");
        // 결재 문서 화면(결재란·결재선 패널)이 쓰는 이름·소속
        assertThat(done.get("drafter_name").asText()).isEqualTo("박사원");
        assertThat(done.get("dept_name").asText()).isEqualTo("글로벌IT팀");
        assertThat(done.get("steps").get(0).get("approver_name").asText()).isEqualTo("김관리자 (겸직)");
        assertThat(done.get("steps").get(0).get("approver_dept").asText()).isEqualTo("글로벌IT팀");
    }

    // ---------------------------------------------------------------- 2. 병렬 합의

    @Test @Order(2)
    void 병렬_합의는_같은_단계번호로_동시에_진행되고_모두_합의해야_넘어간다() throws Exception {
        long docId = submit(List.of(e("AGREEMENT", "kr.a1"), e("AGREEMENT", "kr.a2"), e("APPROVAL", "admin.kr")), "PARALLEL");
        JsonNode steps = myDoc(docId).get("steps");
        assertThat(steps.get(0).get("step_order").asInt()).isEqualTo(1);
        assertThat(steps.get(1).get("step_order").asInt()).isEqualTo(1);
        assertThat(steps.get(2).get("step_order").asInt()).isEqualTo(2);

        assertThat(contains(box("TODO", a1()), docId)).isTrue();
        assertThat(contains(box("TODO", a2()), docId)).isTrue();
        assertThat(contains(box("TODO", adminKr()), docId)).isFalse();
        // 뒤 단계 결재자는 아직 처리 불가
        decide(docId, "APPROVE", adminKr(), 403);

        decide(docId, "APPROVE", a1(), 200);
        assertThat(myDoc(docId).get("current_step_order").asInt()).isEqualTo(1);
        assertThat(contains(box("TODO", a1()), docId)).isFalse();
        assertThat(contains(box("TODO", a2()), docId)).isTrue();
        // 이미 합의한 사람은 다시 처리할 수 없다
        decide(docId, "APPROVE", a1(), 403);

        decide(docId, "APPROVE", a2(), 200);
        assertThat(myDoc(docId).get("current_step_order").asInt()).isEqualTo(2);
        assertThat(contains(box("TODO", adminKr()), docId)).isTrue();

        assertThat(decide(docId, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");

        // 병렬 합의자 한 명이 반대하면 문서는 반려
        long rejected = submit(List.of(e("AGREEMENT", "kr.a1"), e("AGREEMENT", "kr.a2"), e("APPROVAL", "admin.kr")), "PARALLEL");
        assertThat(decide(rejected, "REJECT", a2(), 200).get("stepStatus").asText()).isEqualTo("DISAGREED");
        assertThat(myDoc(rejected).get("status").asText()).isEqualTo("REJECTED");
        decide(rejected, "APPROVE", a1(), 409);
    }

    // ---------------------------------------------------------------- 3. 전결 제한

    @Test @Order(3)
    void 합의가_남아_있으면_전결할_수_없다() throws Exception {
        // 뒤에 합의가 남은 결재자의 전결은 거부 (LEAVE_REQ 는 CRITICAL 이 아니므로 다른 규칙으로 막히지 않는다)
        long docId = submit(List.of(e("APPROVAL", "admin.kr"), e("AGREEMENT", "kr.a1"), e("APPROVAL", "ceo.kr")), null);
        decide(docId, "ARBITRARY", adminKr(), 403);
        assertThat(myDoc(docId).get("status").asText()).isEqualTo("IN_PROGRESS");

        // 병렬 합의 단계에서 합의자의 전결은 거부 (합의 단계는 전결 불가)
        long parallel = submit(List.of(e("AGREEMENT", "kr.a1"), e("AGREEMENT", "kr.a2"), e("APPROVAL", "admin.kr")), "PARALLEL");
        decide(parallel, "ARBITRARY", a1(), 400);
        assertThat(myDoc(parallel).get("status").asText()).isEqualTo("IN_PROGRESS");

        // 남은 합의가 없고 지정 결재자 본인이면 전결 가능
        long plain = submit(List.of(e("APPROVAL", "admin.kr")), null);
        assertThat(decide(plain, "ARBITRARY", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");
    }

    // ---------------------------------------------------------------- 4. 검증

    @Test @Order(4)
    void 잘못된_편집_결재선은_거부된다() throws Exception {
        assertThat(submitStatus(Map.of("line", List.of()))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "admin.kr"), e("AGREEMENT", "kr.a1"))))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "staff.kr"))))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "admin.kr"), e("AGREEMENT", "admin.kr"), e("APPROVAL", "ceo.kr"))))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "staff.vn"))))).isEqualTo(422);
        assertThat(submitStatus(Map.of("line", List.of(e("BOSS", "admin.kr"))))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "admin.kr")), "referenceUserIds", List.of("admin.kr")))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "admin.kr")), "agreementMode", "X"))).isEqualTo(400);
        // 형식 오류: 문자열이 아닌 목록
        assertThat(submitStatus(Map.of("line", "admin.kr"))).isEqualTo(400);
    }

    // ---------------------------------------------------------------- 5. 기존 요청 호환

    @Test @Order(5)
    void line_없는_기존_요청은_양식_결재선에_추가_합의를_붙인다() throws Exception {
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId(), "title", "legacy",
            "agreementUserIds", List.of("kr.a1"))).with(staffKr()), 200).get("docId").asLong();
        JsonNode steps = myDoc(docId).get("steps");
        assertThat(steps).hasSize(2);
        assertThat(steps.get(0).get("approver_user_id").asText()).isEqualTo("admin.kr");
        assertThat(steps.get(1).get("step_type").asText()).isEqualTo("AGREEMENT");
        assertThat(steps.get(1).get("approver_user_id").asText()).isEqualTo("kr.a1");
    }

    // ---------------------------------------------------------------- 6. 임시 저장

    @Test @Order(6)
    void 임시저장에_편집_결재선과_합의방식이_남고_이어서_상신된다() throws Exception {
        List<Map<String, String>> line = List.of(e("AGREEMENT", "kr.a1"), e("AGREEMENT", "kr.a2"), e("APPROVAL", "admin.kr"));
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("formId", leaveId());
        draft.put("title", "draft-line");
        draft.put("saveAsDraft", true);
        draft.put("line", line);
        draft.put("agreementMode", "PARALLEL");
        long docId = json(postJson("/approvals/documents", draft).with(staffKr()), 200).get("docId").asLong();

        JsonNode payload = om.readTree(findDoc(box("TEMP", staffKr()), docId).get("payload_json").asText());
        JsonNode saved = payload.get("draftLine");
        assertThat(saved.get("agreementMode").asText()).isEqualTo("PARALLEL");
        assertThat(saved.get("line")).hasSize(3);
        assertThat(saved.get("line").get(0).get("type").asText()).isEqualTo("AGREEMENT");
        assertThat(saved.get("line").get(0).get("userId").asText()).isEqualTo("kr.a1");
        assertThat(saved.get("line").get(2).get("userId").asText()).isEqualTo("admin.kr");

        Map<String, Object> submit = new LinkedHashMap<>();
        submit.put("formId", leaveId());
        submit.put("title", "draft-line");
        submit.put("line", line);
        submit.put("agreementMode", "PARALLEL");
        assertThat(json(putJson("/approvals/documents/" + docId, submit).with(staffKr()), 200).get("status").asText())
            .isEqualTo("IN_PROGRESS");
        JsonNode steps = myDoc(docId).get("steps");
        assertThat(steps.get(0).get("step_order").asInt()).isEqualTo(1);
        assertThat(steps.get(1).get("step_order").asInt()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 7. 기본 결재선 · 조직도

    @Test @Order(7)
    void 기본_결재선은_기안자_기준으로_풀리고_조직도에는_직위명_필드가_있다() throws Exception {
        long capexId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "CAPEX_APPROVAL");
        JsonNode line = json(get("/bff/v1/approvals/forms/" + capexId + "/default-line").with(staffKr()), 200).get("line");
        assertThat(line).hasSize(2);
        assertThat(line.get(0).get("userId").asText()).isEqualTo("admin.kr");
        assertThat(line.get(0).get("type").asText()).isEqualTo("APPROVAL");
        assertThat(line.get(0).get("role").asText()).isEqualTo("DEPT_HEAD");
        assertThat(line.get(1).get("userId").asText()).isEqualTo("ceo.kr");
        assertThat(line.get(1).get("role").asText()).isEqualTo("ENTITY_HEAD");

        JsonNode org = json(get("/bff/v1/approvals/org").with(staffKr()), 200);
        assertThat(org.get("departments")).isNotEmpty();
        boolean itDept = false;
        for (JsonNode d : org.get("departments")) if ("DEPT-KR-IT".equals(d.get("dept_id").asText())) itDept = true;
        assertThat(itDept).isTrue();
        JsonNode members = org.get("members");
        assertThat(members).isNotEmpty();
        List<String> ids = new ArrayList<>();
        for (JsonNode m : members) {
            assertThat(m.has("position_title")).isTrue();
            ids.add(m.get("user_id").asText());
        }
        assertThat(ids).contains("admin.kr", "ceo.kr", "staff.kr", "kr.a1").doesNotContain("staff.vn");
    }

    // ---------------------------------------------------------------- 8. 양식 기본 결재선 관리

    @Test @Order(8)
    void 관리자는_양식_기본_결재선에_특정인을_지정할_수_있다() throws Exception {
        long formId = formId(json(get("/bff/v1/approvals/forms").with(adminKr()), 200), "KR_TPL_TEST");
        List<Map<String, Object>> steps = List.of(
            Map.of("type", "AGREEMENT", "userId", "kr.g1"),
            Map.of("type", "APPROVAL", "role", "DEPT_HEAD"));

        // 일반 사용자는 양식을 수정할 수 없다
        mvc.perform(putJson("/admin/approval-forms/" + formId, Map.of("defaultSteps", steps)).with(staffKr()))
            .andExpect(status().isForbidden());

        json(putJson("/admin/approval-forms/" + formId, Map.of("defaultSteps", steps)).with(adminKr()), 200);
        JsonNode line = json(get("/bff/v1/approvals/forms/" + formId + "/default-line").with(staffKr()), 200).get("line");
        assertThat(line).hasSize(2);
        assertThat(line.get(0).get("type").asText()).isEqualTo("AGREEMENT");
        assertThat(line.get(0).get("userId").asText()).isEqualTo("kr.g1");
        assertThat(line.get(1).get("type").asText()).isEqualTo("APPROVAL");
        assertThat(line.get(1).get("userId").asText()).isEqualTo("admin.kr");

        // 역할과 특정인을 동시에 지정한 단계는 거부
        json(putJson("/admin/approval-forms/" + formId,
            Map.of("defaultSteps", List.of(Map.of("type", "APPROVAL", "role", "DEPT_HEAD", "userId", "admin.kr")))).with(adminKr()), 400);
        // 전사 공통(ALL) 양식에는 특정인 지정 불가
        long leaveId = leaveId();
        json(putJson("/admin/approval-forms/" + leaveId,
            Map.of("defaultSteps", List.of(Map.of("type", "APPROVAL", "userId", "admin.kr")))).with(adminKr()), 400);
        // 거부된 수정은 기존 값을 바꾸지 않는다
        JsonNode again = json(get("/bff/v1/approvals/forms/" + formId + "/default-line").with(staffKr()), 200).get("line");
        assertThat(again.get(0).get("userId").asText()).isEqualTo("kr.g1");
    }

    // ---------------------------------------------------------------- 9. 나의 결재선

    @Test @Order(9)
    void 나의_결재선은_본인만_저장_조회_삭제하고_같은_이름은_덮어쓴다() throws Exception {
        Map<String, Object> save = Map.of("name", "팀 결재", "agreementMode", "PARALLEL",
            "entries", List.of(e("AGREEMENT", "kr.a1"), e("AGREEMENT", "kr.a2"), e("APPROVAL", "admin.kr")));
        long lineId = json(postJson("/approvals/my-lines", save).with(staffKr()), 200).get("lineId").asLong();

        JsonNode mine = json(get("/bff/v1/approvals/my-lines").with(staffKr()), 200);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("name").asText()).isEqualTo("팀 결재");
        assertThat(mine.get(0).get("agreementMode").asText()).isEqualTo("PARALLEL");
        assertThat(mine.get(0).get("entries")).hasSize(3);

        // 같은 이름은 덮어쓴다 (같은 lineId, 내용 교체)
        long again = json(postJson("/approvals/my-lines", Map.of("name", "팀 결재",
            "entries", List.of(e("APPROVAL", "ceo.kr")))).with(staffKr()), 200).get("lineId").asLong();
        assertThat(again).isEqualTo(lineId);
        mine = json(get("/bff/v1/approvals/my-lines").with(staffKr()), 200);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("entries")).hasSize(1);
        assertThat(mine.get(0).get("agreementMode").asText()).isEqualTo("SEQUENTIAL");

        // 다른 사용자는 보지도 지우지도 못한다
        assertThat(json(get("/bff/v1/approvals/my-lines").with(ceoKr()), 200)).isEmpty();
        json(delete("/bff/v1/approvals/my-lines/" + lineId).with(csrf()).with(ceoKr()), 404);
        assertThat(json(get("/bff/v1/approvals/my-lines").with(staffKr()), 200)).hasSize(1);

        // 잘못된 항목은 거부 (빈 목록, 마지막이 합의, 본인 포함, 타 법인, 이름 없음)
        json(postJson("/approvals/my-lines", Map.of("name", "bad", "entries", List.of())).with(staffKr()), 400);
        json(postJson("/approvals/my-lines", Map.of("name", "bad", "entries", List.of(e("AGREEMENT", "kr.a1")))).with(staffKr()), 400);
        json(postJson("/approvals/my-lines", Map.of("name", "bad", "entries", List.of(e("APPROVAL", "staff.kr")))).with(staffKr()), 400);
        json(postJson("/approvals/my-lines", Map.of("name", "bad", "entries", List.of(e("APPROVAL", "staff.vn")))).with(staffKr()), 422);
        // 거부 응답에는 서비스가 쓴 사유가 detail 로 담긴다 (화면 알림에 그대로 보인다)
        assertThat(json(postJson("/approvals/my-lines", Map.of("name", " ", "entries", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 400)
            .get("detail").asText()).isEqualTo("결재선 이름은 1~100자여야 합니다.");
        json(postJson("/approvals/my-lines", Map.of("name", "bad", "agreementMode", "X",
            "entries", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 400);
        assertThat(json(get("/bff/v1/approvals/my-lines").with(staffKr()), 200)).hasSize(1);

        // 본인 결재선 삭제
        json(delete("/bff/v1/approvals/my-lines/" + lineId).with(csrf()).with(staffKr()), 200);
        assertThat(json(get("/bff/v1/approvals/my-lines").with(staffKr()), 200)).isEmpty();
        json(delete("/bff/v1/approvals/my-lines/" + lineId).with(csrf()).with(staffKr()), 404);
    }

    /** 휴가신청서(구조화 양식): 분류·정의 제공, 필수 항목은 상신 때만, 사용일수는 서버 계산, 기안의견 저장 */
    @Test @Order(10)
    void structuredLeaveFormAndDrafterOpinion() throws Exception {
        JsonNode forms = json(get("/bff/v1/approvals/forms").with(staffKr()), 200);
        long leaveForm = formId(forms, "LEAVE_FORM");
        for (JsonNode f : forms) {
            if ("LEAVE_FORM".equals(f.get("form_code").asText())) {
                assertThat(f.get("category_name").asText()).isEqualTo("근태");
                assertThat(om.readTree(f.get("schema_json").asText()).get("retentionYears").asInt()).isEqualTo(10);
            }
            if ("LEAVE_REQ".equals(f.get("form_code").asText())) assertThat(f.get("form_name").asText()).isEqualTo("일반 기안");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("formId", leaveForm);
        body.put("title", "연차 신청");
        body.put("line", List.of(e("APPROVAL", "admin.kr")));
        // 임시 저장은 일부 항목만 있어도 된다
        body.put("fields", Map.of("reason", "가족 행사"));
        body.put("saveAsDraft", true);
        json(postJson("/approvals/documents", body).with(staffKr()), 200);

        // 상신은 필수 항목(휴가 종류·기간)이 없으면 400, 양식에 없는 항목도 400
        body.put("saveAsDraft", false);
        json(postJson("/approvals/documents", body).with(staffKr()), 400);
        body.put("fields", Map.of("leaveType", "연차", "period", Map.of("from", "2026-12-04", "to", "2026-12-08"), "reason", "가족 행사", "salary", "1"));
        json(postJson("/approvals/documents", body).with(staffKr()), 400);

        body.put("fields", Map.of("leaveType", "연차", "period", Map.of("from", "2026-12-04", "to", "2026-12-08", "days", 9), "reason", "가족 행사"));
        body.put("opinion", "급한 일정입니다.");
        long docId = json(postJson("/approvals/documents", body).with(staffKr()), 200).get("docId").asLong();

        JsonNode payload = om.readTree(myDoc(docId).get("payload_json").asText());
        assertThat(payload.at("/fields/period/days").asDouble()).isEqualTo(3.0); // 금·월·화, 클라이언트 값 9 무시
        assertThat(payload.at("/fields/leaveType").asText()).isEqualTo("연차");
        assertThat(payload.get("opinion").asText()).isEqualTo("급한 일정입니다.");
        try (Connection c = ownerConnection(); Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT comments FROM approval_histories WHERE action_type = 'SUBMIT' AND doc_id = " + docId)) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("급한 일정입니다.");
        }
    }

    @Test @Order(11)
    void 관리자가_만든_표_양식으로_문서를_상신한다() throws Exception {
        Map<String, Object> schema = Map.of("fields", List.of(Map.of("key", "card", "label", "명함", "type", "grid", "required", true,
            "rows", List.of("이름", "부서"), "columns", List.of("한글", "영문"))));
        Map<String, Object> create = Map.of("formCode", "GRID_IT", "formName", "표 시험", "schema", schema, "categoryCode", "HR");
        mvc.perform(postJson("/admin/approval-forms", create).with(staffKr())).andExpect(status().isForbidden());
        json(postJson("/admin/approval-forms", Map.of("formCode", "GRID_BAD", "formName", "x", "schema", schema, "categoryCode", "NOPE")).with(adminKr()), 400);
        long formId = json(postJson("/admin/approval-forms", create).with(adminKr()), 200).get("formId").asLong();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("formId", formId);
        body.put("title", "명함 신청");
        body.put("line", List.of(e("APPROVAL", "admin.kr")));
        body.put("fields", Map.of("card", Map.of("9", Map.of("0", "x"))));
        json(postJson("/approvals/documents", body).with(staffKr()), 400);
        body.put("fields", Map.of("card", Map.of("0", Map.of("0", "홍길동"))));
        long docId = json(postJson("/approvals/documents", body).with(staffKr()), 200).get("docId").asLong();
        JsonNode payload = om.readTree(myDoc(docId).get("payload_json").asText());
        assertThat(payload.at("/fields/card/0/0").asText()).isEqualTo("홍길동");
        assertThat(payload.at("/fieldDefs/0/type").asText()).isEqualTo("grid");
    }

    // ---------------------------------------------------------------- 12. 댓글·반려 사유

    @Test @Order(12)
    void 문서_관여자만_댓글을_쓰고_본인것만_지우며_반려는_사유가_필요하다() throws Exception {
        long docId = submit(List.of(e("APPROVAL", "admin.kr")), null);
        String path = "/approvals/documents/" + docId + "/comments";

        json(postJson(path, Map.of("body", "확인 부탁드립니다")).with(internal(staffKr())), 200);
        JsonNode list = json(postJson(path, Map.of("body", "검토 중입니다")).with(internal(adminKr())), 200);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("author_name").asText()).isEqualTo("박사원");
        assertThat(list.get(1).get("mine").asBoolean()).isTrue();
        json(postJson(path, Map.of("body", "   ")).with(internal(staffKr())), 400);
        // 결재선 밖 사람은 읽지도 쓰지도 못한다
        json(get("/bff/v1" + path).with(internal(ceoKr())), 403);
        json(postJson(path, Map.of("body", "x")).with(internal(ceoKr())), 403);
        // 남의 댓글은 못 지우고 내 댓글은 지운다
        long adminComment = list.get(1).get("comment_id").asLong();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/bff/v1/approvals/comments/" + adminComment)
            .with(csrf()).with(internal(staffKr()))).andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/bff/v1/approvals/comments/" + adminComment)
            .with(csrf()).with(internal(adminKr()))).andExpect(status().isOk());
        assertThat(json(get("/bff/v1" + path).with(internal(staffKr())), 200)).hasSize(1);

        // 반려는 사유 없이 거부되고, 사유는 결재선 단계에 남는다
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "REJECT", "comment", " ")).with(internal(adminKr())), 400);
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "REJECT", "comment", "일정 조정 필요")).with(internal(adminKr())), 200);
        JsonNode step = myDoc(docId).get("steps").get(0);
        assertThat(step.get("decision_status").asText()).isEqualTo("REJECTED");
        assertThat(step.get("comment").asText()).isEqualTo("일정 조정 필요");
    }

    // ---------------------------------------------------------------- 13~16. S01 결재 코어 확장

    private static RequestPostProcessor g1() { return user("kr.g1", "EMPLOYEE"); }

    /** staff.kr 의 휴가신청서(LEAVE_FORM) 상신 본문. line 이 null 이면 양식 기본 결재선 */
    private Map<String, Object> leaveFormBody(List<Map<String, String>> line) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("formId", formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_FORM"));
        body.put("title", "휴가 S01");
        body.put("fields", Map.of("leaveType", "연차", "period", Map.of("from", "2026-12-04", "to", "2026-12-04"), "reason", "개인"));
        if (line != null) body.put("line", line);
        return body;
    }

    @Test @Order(13)
    void 휴가신청서_기본결재선은_총무팀_매핑으로_부서장_결재_뒤_합의한다() throws Exception {
        // 총무팀(합성) 부서와 부서장 kr.g1 (겸직, 주 소속 아님)
        try (Connection c = ownerConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO erp_departments (dept_id, company_code, dept_name) VALUES ('DEPT-KR-GA', 'KR', '총무팀') ON CONFLICT DO NOTHING");
            st.executeUpdate("INSERT INTO user_dept_assignments (user_id, company_code, dept_id, position_role, is_primary, valid_from_utc) " +
                "VALUES ('kr.g1', 'KR', 'DEPT-KR-GA', 'DEPT_HEAD', FALSE, NOW() - INTERVAL '1 day') ON CONFLICT DO NOTHING");
        }
        // 매핑 전에는 총무팀 역할을 풀 수 없어 상신 불가 (fail-closed)
        json(postJson("/approvals/documents", leaveFormBody(null)).with(staffKr()), 422);

        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "GA_TEAM", "deptId", "DEPT-KR-GA")).with(adminKr()), 200);
        long docId = json(postJson("/approvals/documents", leaveFormBody(null)).with(staffKr()), 200).get("docId").asLong();
        JsonNode doc = myDoc(docId);
        JsonNode steps = doc.get("steps");
        assertThat(steps).hasSize(2);
        assertThat(steps.get(0).get("approver_user_id").asText()).isEqualTo("admin.kr");
        assertThat(steps.get(0).get("step_type").asText()).isEqualTo("APPROVAL");
        assertThat(steps.get(1).get("approver_user_id").asText()).isEqualTo("kr.g1");
        assertThat(steps.get(1).get("step_type").asText()).isEqualTo("AGREEMENT");
        // 처리 기한: 1단계 12시간 SLA → 문서·단계 due_at, 방금 상신이므로 정상
        assertThat(doc.get("due_at").isNull()).isFalse();
        assertThat(steps.get(0).get("due_at").isNull()).isFalse();
        assertThat(doc.get("delay").asText()).isEqualTo("ON_TRACK");

        // 합의가 남아 있으므로 부서장 전결 불가, 결재 → 합의 순서로 완료
        decide(docId, "ARBITRARY", adminKr(), 403);
        decide(docId, "APPROVE", g1(), 403);
        assertThat(decide(docId, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(decide(docId, "APPROVE", g1(), 200).get("status").asText()).isEqualTo("APPROVED");
        assertThat(myDoc(docId).get("delay").asText()).isEqualTo("NONE");

        // 재기안: 원문서를 가리키고 양식 항목 정의(fieldDefs) 스냅샷을 유지
        long redraft = json(postJson("/approvals/documents/" + docId + "/redraft", Map.of()).with(staffKr()), 200).get("docId").asLong();
        JsonNode draft = findDoc(box("TEMP", staffKr()), redraft);
        assertThat(draft.get("origin_doc_id").asLong()).isEqualTo(docId);
        JsonNode payload = om.readTree(draft.get("payload_json").asText());
        assertThat(payload.get("fieldDefs").isArray()).isTrue();
        assertThat(payload.at("/fields/leaveType").asText()).isEqualTo("연차");
    }

    @Test @Order(14)
    void 결재_뒤_합의는_허용된_양식에서만_편집_결재선으로_쓸_수_있다() throws Exception {
        List<Map<String, String>> trailing = List.of(e("APPROVAL", "admin.kr"), e("AGREEMENT", "kr.a1"));
        json(postJson("/approvals/documents", leaveFormBody(trailing)).with(staffKr()), 200);
        assertThat(submitStatus(Map.of("line", trailing))).isEqualTo(400); // LEAVE_REQ
    }

    @Test @Order(15)
    void 후결은_완료_뒤_확인만_하고_문서_상태를_바꾸지_않는다() throws Exception {
        // 후결은 맨 끝에만, 최대 3명
        assertThat(submitStatus(Map.of("line", List.of(e("POST_APPROVAL", "kr.a1"), e("APPROVAL", "admin.kr"))))).isEqualTo(400);
        assertThat(submitStatus(Map.of("line", List.of(e("APPROVAL", "admin.kr"), e("POST_APPROVAL", "kr.a1"),
            e("POST_APPROVAL", "kr.a2"), e("POST_APPROVAL", "kr.g1"), e("POST_APPROVAL", "ceo.kr"))))).isEqualTo(400);

        long docId = submit(List.of(e("APPROVAL", "admin.kr"), e("POST_APPROVAL", "kr.a1")), null);
        assertThat(contains(box("TODO", a1()), docId)).isFalse();

        assertThat(decide(docId, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        assertThat(contains(box("TODO", a1()), docId)).isTrue();
        decide(docId, "REJECT", a1(), 400);
        decide(docId, "APPROVE", a2(), 409);
        assertThat(decide(docId, "APPROVE", a1(), 200).get("stepStatus").asText()).isEqualTo("POST_APPROVED");

        assertThat(myDoc(docId).get("status").asText()).isEqualTo("APPROVED");
        assertThat(contains(box("TODO", a1()), docId)).isFalse();
    }

    @Test @Order(16)
    void 전결하면_남은_결재와_합의는_건너뜀으로_닫힌다() throws Exception {
        long docId = submit(List.of(e("APPROVAL", "admin.kr"), e("APPROVAL", "kr.a1")), null);
        assertThat(decide(docId, "ARBITRARY", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        assertThat(myDoc(docId).get("steps").get(1).get("decision_status").asText()).isEqualTo("SKIPPED");
    }

    // ---------------------------------------------------------------- 17. S02 양식 버전·단계 권한

    /** v2: 총무팀 확인란(gaMemo)은 기안자에게 숨기고, 총무팀(GA_TEAM 역할) 합의자만 입력 */
    private static Map<String, Object> s02Schema() {
        return Map.of(
            "schemaVersion", 2,
            "fields", List.of(Map.of("key", "memo", "label", "메모", "type", "text"),
                Map.of("key", "gaMemo", "label", "총무팀 확인", "type", "textarea")),
            "layout", Map.of("sections", List.of(Map.of("columns", 1, "rows", List.of(
                List.of(Map.of("field", "memo")), List.of(Map.of("field", "gaMemo")))))),
            "permissions", List.of(
                Map.of("stage", "DRAFT", "fields", List.of("gaMemo"), "access", "hidden"),
                Map.of("stage", "AGREEMENT", "role", "GA_TEAM", "fields", List.of("gaMemo"), "access", "editable")));
    }

    private JsonNode decideWith(long docId, Map<String, Object> fields, RequestPostProcessor who, int expected) throws Exception {
        return json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE", "fields", fields))
            .with(internal(who)), expected);
    }

    private static List<String> fieldKeys(JsonNode doc) throws Exception {
        List<String> keys = new ArrayList<>();
        for (JsonNode d : new ObjectMapper().readTree(doc.get("payload_json").asText()).path("fieldDefs")) keys.add(d.get("key").asText());
        return keys;
    }

    @Test @Order(17)
    void 버전_게시_뒤_새_문서는_새_버전_옛_문서는_옛_정의이고_단계_권한을_서버가_강제한다() throws Exception {
        // 양식 생성 = version 1 게시 (기존 관리자 화면 호환)
        long formId = json(postJson("/admin/approval-forms", Map.of("formCode", "KR_S02_FORM", "formName", "S02 양식",
            "schema", Map.of("fields", List.of(Map.of("key", "memo", "label", "메모", "type", "text"))))).with(adminKr()), 200).get("formId").asLong();
        JsonNode versions = json(get("/bff/v1/admin/approval-forms/" + formId + "/versions").with(adminKr()), 200);
        assertThat(versions).hasSize(1);
        assertThat(versions.get(0).get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(versions.get(0).get("is_current").asBoolean()).isTrue();
        long v1 = versions.get(0).get("version_id").asLong();

        long oldDoc = json(postJson("/approvals/documents", Map.of("formId", formId, "title", "s02-old", "fields", Map.of("memo", "old"),
            "line", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 200).get("docId").asLong();

        // DRAFT → 수정 → 게시. 게시된 버전은 못 고치고, 지금 쓰는 버전은 폐기 불가
        String base = "/admin/approval-forms/" + formId + "/versions";
        JsonNode draft = json(postJson(base, Map.of("schema", Map.of("fields", List.of()))).with(adminKr()), 200);
        assertThat(draft.get("status").asText()).isEqualTo("DRAFT");
        assertThat(draft.get("versionNo").asInt()).isEqualTo(2);
        long v2 = draft.get("versionId").asLong();
        json(putJson(base + "/" + v2, Map.of("schema", s02Schema())).with(adminKr()), 200);
        json(postJson(base + "/" + v2 + "/publish", Map.of()).with(adminKr()), 200);
        json(putJson(base + "/" + v2, Map.of("schema", s02Schema())).with(adminKr()), 409);
        json(postJson(base + "/" + v2 + "/publish", Map.of()).with(adminKr()), 409);
        json(postJson(base + "/" + v2 + "/retire", Map.of()).with(adminKr()), 409);
        json(postJson(base + "/" + v1 + "/retire", Map.of()).with(adminKr()), 200);

        // 옛 문서는 저장 시점 정의(memo 하나)로 열리고, v1 문서는 결재 단계에서 항목을 바꿀 수 없다
        assertThat(fieldKeys(myDoc(oldDoc))).containsExactly("memo");
        decideWith(oldDoc, Map.of("memo", "changed"), adminKr(), 403);
        decide(oldDoc, "APPROVE", adminKr(), 200);

        // 새 문서: 기안 단계에서 숨김 항목은 입력 불가, 응답에서도 빠진다
        Map<String, Object> body = new LinkedHashMap<>(Map.of("formId", formId, "title", "s02-new",
            "line", List.of(e("AGREEMENT", "kr.g1"), e("APPROVAL", "admin.kr"))));
        body.put("fields", Map.of("memo", "new", "gaMemo", "drafter"));
        json(postJson("/approvals/documents", body).with(staffKr()), 403);
        body.put("fields", Map.of("memo", "new"));
        long newDoc = json(postJson("/approvals/documents", body).with(staffKr()), 200).get("docId").asLong();
        try (Connection c = ownerConnection(); Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("SELECT form_version_id FROM approval_documents WHERE doc_id = " + newDoc)) {
            rs.next();
            assertThat(rs.getLong(1)).isEqualTo(v2);
        }
        JsonNode mine = myDoc(newDoc);
        assertThat(fieldKeys(mine)).containsExactly("memo");
        assertThat(mine.get("editable_fields")).isEmpty();

        // 총무팀(GA_TEAM 매핑 부서장 kr.g1) 합의 단계만 gaMemo 를 고칠 수 있다
        JsonNode atG1 = findDoc(box("TODO", g1()), newDoc);
        assertThat(atG1.get("editable_fields").toString()).isEqualTo("[\"gaMemo\"]");
        decideWith(newDoc, Map.of("memo", "tampered"), g1(), 403);
        decideWith(newDoc, Map.of("gaMemo", "확인함"), g1(), 200);

        JsonNode atAdmin = findDoc(box("TODO", adminKr()), newDoc);
        assertThat(om.readTree(atAdmin.get("payload_json").asText()).at("/fields/gaMemo").asText()).isEqualTo("확인함");
        assertThat(atAdmin.get("editable_fields")).isEmpty();
        decideWith(newDoc, Map.of("gaMemo", "admin"), adminKr(), 403);
        decide(newDoc, "APPROVE", adminKr(), 200);

        // 기안자에게는 끝까지 숨김 (값·정의 모두)
        JsonNode done = myDoc(newDoc);
        assertThat(fieldKeys(done)).doesNotContain("gaMemo");
        assertThat(done.get("payload_json").asText()).doesNotContain("확인함");

        // PDF(한글 표 양식): 결재자는 총무팀 확인란까지, 기안자 PDF 에는 숨김 항목이 없다
        assertThat(pdfText(newDoc, adminKr())).contains("S02 양식", "메모", "new", "총무팀 확인", "확인함", "결재", "합의");
        assertThat(pdfText(newDoc, staffKr())).contains("메모", "new").doesNotContain("총무팀 확인").doesNotContain("확인함");
    }

    // ---------------------------------------------------------------- 18. S03.1 문서정보(공개여부·보존연한)·새 양식 한 번에 만들기

    @Test @Order(18)
    void 문서정보는_임시저장_상신_재기안으로_이어지고_보존연한은_양식_기본값을_따른다() throws Exception {
        // 디자이너 모달의 새 양식 저장: 정보·정의·결재 뒤 합의 허용을 한 번에 보낸다 (v1 게시)
        Map<String, Object> form = new LinkedHashMap<>(Map.of("formCode", "KR_S031_FORM", "formName", "S03.1 양식",
            "schema", Map.of("retentionYears", 5, "fields", List.of(Map.of("key", "memo", "label", "메모", "type", "text")))));
        form.put("allowTrailingAgreement", true);
        JsonNode created = json(postJson("/admin/approval-forms", form).with(adminKr()), 200);
        assertThat(created.get("allowTrailingAgreement").asBoolean()).isTrue();
        long formId = created.get("formId").asLong();
        JsonNode listed = null;
        for (JsonNode f : json(get("/bff/v1/approvals/forms").with(staffKr()), 200)) if (f.get("form_id").asLong() == formId) listed = f;
        assertThat(listed).isNotNull();
        assertThat(listed.get("allow_trailing_agreement").asBoolean()).isTrue();

        // 임시 저장: 보존연한을 비우면 양식 기본값(5년)이 적용된다
        Map<String, Object> body = new LinkedHashMap<>(Map.of("formId", formId, "title", "s031-meta", "fields", Map.of("memo", "m"),
            "line", List.of(e("APPROVAL", "admin.kr")), "saveAsDraft", true, "isPublic", true));
        long docId = json(postJson("/approvals/documents", body).with(staffKr()), 200).get("docId").asLong();
        JsonNode temp = findDoc(box("TEMP", staffKr()), docId);
        assertThat(temp.get("is_public").asBoolean()).isTrue();
        assertThat(temp.get("retention_years").isNull()).isTrue();
        assertThat(temp.get("effective_retention_years").asInt()).isEqualTo(5);

        // 허용 목록 밖(7년)·문자열은 400
        body.put("retentionYears", 7);
        json(putJson("/approvals/documents/" + docId, body).with(staffKr()), 400);
        body.put("retentionYears", "10");
        json(putJson("/approvals/documents/" + docId, body).with(staffKr()), 400);

        // 상신: 문서 값(10년)이 양식 기본값보다 먼저다
        body.put("retentionYears", 10);
        body.put("saveAsDraft", false);
        json(putJson("/approvals/documents/" + docId, body).with(staffKr()), 200);
        JsonNode sent = myDoc(docId);
        assertThat(sent.get("is_public").asBoolean()).isTrue();
        assertThat(sent.get("retention_years").asInt()).isEqualTo(10);
        assertThat(sent.get("effective_retention_years").asInt()).isEqualTo(10);

        // 완료 뒤 재기안: 문서정보를 그대로 이어받는다
        decide(docId, "APPROVE", adminKr(), 200);
        long redraft = json(postJson("/approvals/documents/" + docId + "/redraft", Map.of()).with(staffKr()), 200).get("docId").asLong();
        JsonNode copy = findDoc(box("TEMP", staffKr()), redraft);
        assertThat(copy.get("is_public").asBoolean()).isTrue();
        assertThat(copy.get("retention_years").asInt()).isEqualTo(10);
    }

    // ---------------------------------------------------------------- 19. S04 구 양식 가져오기·v1 변환·기본 결재선 기한

    @Test @Order(19)
    void 가져온_양식을_고쳐_게시하면_기안_결재가_되고_v1_변환은_옛_문서를_바꾸지_않는다() throws Exception {
        byte[] html;
        try (java.io.InputStream in = getClass().getResourceAsStream("/form-import/leave_basic.html")) {
            html = in.readAllBytes();
        }
        JsonNode report = json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/bff/v1/admin/approval-forms/import")
            .file(new org.springframework.mock.web.MockMultipartFile("files", "leave_basic.html", "text/html", html))
            .with(csrf()).with(adminKr()), 200);
        long formId = report.get(0).get("formId").asLong();
        long draftId = report.get(0).get("versionId").asLong();
        String base = "/admin/approval-forms/" + formId + "/versions";

        // 디자이너 수정(신청자 라벨) → 초안 저장 → 게시
        JsonNode versions = json(get("/bff/v1" + base).with(adminKr()), 200);
        assertThat(versions.get(0).get("origin").asText()).isEqualTo("HTML_IMPORT");
        assertThat(versions.get(0).get("source_file_name").asText()).isEqualTo("leave_basic.html");
        com.fasterxml.jackson.databind.node.ObjectNode schema =
            (com.fasterxml.jackson.databind.node.ObjectNode) om.readTree(versions.get(0).get("schema_json").asText());
        for (JsonNode f : schema.get("fields")) {
            if ("applicant".equals(f.get("key").asText())) ((com.fasterxml.jackson.databind.node.ObjectNode) f).put("label", "신청자명");
        }
        json(putJson(base + "/" + draftId, Map.of("schema", schema)).with(adminKr()), 200);
        json(postJson(base + "/" + draftId + "/publish", Map.of()).with(adminKr()), 200);

        // 사용 전환 + 기본 결재선 처리 기한 12h. 이름만 다시 저장해도(기본 결재선 없이) 기한이 남는다
        json(putJson("/admin/approval-forms/" + formId, Map.of("active", true,
            "defaultSteps", List.of(Map.of("type", "APPROVAL", "role", "DEPT_HEAD", "timeoutHours", 12)))).with(adminKr()), 200);
        json(putJson("/admin/approval-forms/" + formId, Map.of("formName", "가져온 휴가 신청서")).with(adminKr()), 200);
        JsonNode row = null;
        for (JsonNode f : json(get("/bff/v1/admin/approval-forms").with(adminKr()), 200)) if (f.get("form_id").asLong() == formId) row = f;
        assertThat(row).isNotNull();
        assertThat(row.get("active").asBoolean()).isTrue();
        assertThat(om.readTree(row.get("default_steps_json").asText()).get(0).get("timeoutHours").asInt()).isEqualTo(12);
        assertThat(row.get("schema_version").asInt()).isEqualTo(2);
        assertThat(row.get("current_version_no").asInt()).isEqualTo(1);
        assertThat(row.get("draft_version_id").isNull()).isTrue();
        assertThat(row.get("updated_by").asText()).isEqualTo("admin.kr");

        // 기안 → 결재 완료. 문서에는 고친 정의가 스냅샷된다
        long docId = json(postJson("/approvals/documents", Map.of("formId", formId, "title", "s04-import",
            "fields", Map.of("applicant", "홍길동", "leaveType", "연차"), "line", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 200)
            .get("docId").asLong();
        decide(docId, "APPROVE", adminKr(), 200);
        JsonNode done = myDoc(docId);
        assertThat(done.get("status").asText()).isEqualTo("APPROVED");
        assertThat(done.get("payload_json").asText()).contains("신청자명").contains("홍길동").contains("formSchemaVersion");

        // v1 → v2: 초안으로만 만들고, 옛 문서는 그대로, 게시 뒤 새 문서부터 v2
        long v1Form = json(postJson("/admin/approval-forms", Map.of("formCode", "KR_S04_V1", "formName", "S04 v1 양식",
            "schema", Map.of("fields", List.of(Map.of("key", "memo", "label", "메모", "type", "text"))))).with(adminKr()), 200).get("formId").asLong();
        long oldDoc = json(postJson("/approvals/documents", Map.of("formId", v1Form, "title", "s04-v1-old", "fields", Map.of("memo", "old"),
            "line", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 200).get("docId").asLong();
        JsonNode up = json(postJson("/admin/approval-forms/upgrade-v2", Map.of("formIds", List.of(v1Form))).with(adminKr()), 200);
        long v2 = up.get(0).get("versionId").asLong();
        assertThat(up.get(0).get("versionNo").asInt()).isEqualTo(2);
        assertThat(json(postJson("/admin/approval-forms/upgrade-v2", Map.of("formIds", List.of(v1Form))).with(adminKr()), 200)
            .get(0).get("skipped").asText()).contains("초안");
        json(postJson("/admin/approval-forms/" + v1Form + "/versions/" + v2 + "/publish", Map.of()).with(adminKr()), 200);
        assertThat(myDoc(oldDoc).get("payload_json").asText()).doesNotContain("formSchemaVersion");
        assertThat(fieldKeys(myDoc(oldDoc))).containsExactly("memo");
        long newDoc = json(postJson("/approvals/documents", Map.of("formId", v1Form, "title", "s04-v1-new", "fields", Map.of("memo", "new"),
            "line", List.of(e("APPROVAL", "admin.kr")))).with(staffKr()), 200).get("docId").asLong();
        assertThat(myDoc(newDoc).get("payload_json").asText()).contains("formSchemaVersion");

        // 일괄 변환: 이미 v2 인 양식은 건너뛰고 이유를 보고한다
        boolean reported = false;
        for (JsonNode r : json(postJson("/admin/approval-forms/upgrade-v2", Map.of()).with(adminKr()), 200)) {
            if (r.get("formId").asLong() == v1Form) {
                assertThat(r.get("skipped").asText()).contains("이미 v2");
                reported = true;
            }
        }
        assertThat(reported).isTrue();
    }

    private String pdfText(long docId, RequestPostProcessor who) throws Exception {
        byte[] pdf = mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(who)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        try {
            return new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }
}
