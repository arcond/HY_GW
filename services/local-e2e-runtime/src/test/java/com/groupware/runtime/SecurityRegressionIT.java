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
import org.springframework.mock.web.MockMultipartFile;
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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [보안 회귀 통합 테스트]
 * 실제 PostgreSQL 16 컨테이너에 infra/db 초기화 스크립트(스키마·시드·gw_app 계정·FORCE RLS)를 그대로 적용하고,
 * 앱은 운영과 같이 RLS 대상 계정(gw_app)으로 접속한다. 로컬 E2E로 확인했던 공격 시나리오가
 * 코드 변경으로 다시 열리면 이 테스트가 실패한다.
 *
 * 실행: ./gradlew :services:local-e2e-runtime:test  (Docker 필요)
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SecurityRegressionIT {

    /** 테스트 전용 값 (실제 비밀번호 아님) */
    private static final String APP_DB_PASSWORD = "gw_app_test_only";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = initScripts(new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("groupware")
        .withEnv("GW_APP_DB_PASSWORD", APP_DB_PASSWORD)
        .withEnv("TZ", "UTC"));

    /** infra/db 의 초기화 스크립트를 운영 compose와 동일하게 docker-entrypoint-initdb.d에 넣는다 */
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
        // 메일 서버 없음: 알림 메일은 조용히 실패해야 한다 (업무 처리에 영향 없음)
        r.add("spring.mail.host", () -> "127.0.0.1");
        r.add("spring.mail.port", () -> "9");
        r.add("groupware.mailpit.api-url", () -> "http://127.0.0.1:9/api/v1");
        // 10.0.0.0/8 접속만 사내망으로 인정 (MockMvc 기본 127.0.0.1은 사외망)
        r.add("groupware.security.internal-networks", () -> "10.0.0.0/8");
        // 첨부파일은 실행마다 새 임시 디렉터리에 저장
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
    /** 알림 수신자 검증용 (실제 발송 동작은 그대로, 호출만 기록) */
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.groupware.runtime.common.NotificationMailer mailer;

    /** Keycloak 로그인 세션을 흉내낸다. 신원은 preferred_username 클레임에서만 온다. */
    private static RequestPostProcessor user(String userId, String... idpRoles) {
        return oauth2Login().attributes(a -> {
            a.put("sub", userId);
            a.put("preferred_username", userId);
            a.put("roles", List.of(idpRoles));
        });
    }

    /** 사내망(10.x)에서 접속한 요청으로 만든다. 대외비 결재·다운로드 시나리오용 */
    private static RequestPostProcessor internal(RequestPostProcessor login) {
        return req -> {
            req.setRemoteAddr("10.1.2.3");
            return login.postProcessRequest(req);
        };
    }

    private static RequestPostProcessor staffKr() { return user("staff.kr", "EMPLOYEE"); }
    private static RequestPostProcessor ceoKr() { return user("ceo.kr", "EMPLOYEE"); }
    private static RequestPostProcessor adminKr() { return user("admin.kr", "EMPLOYEE", "SYSTEM_ADMIN"); }
    private static RequestPostProcessor staffVn() { return user("staff.vn", "EMPLOYEE"); }

    private MockHttpServletRequestBuilder postJson(String path, Object body) throws Exception {
        return post("/bff/v1" + path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body));
    }

    private MockHttpServletRequestBuilder deleteReq(String path) {
        return delete("/bff/v1" + path).with(csrf());
    }

    private JsonNode json(MockHttpServletRequestBuilder req, int expectedStatus) throws Exception {
        String body = mvc.perform(req).andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? om.nullNode() : om.readTree(body);
    }

    // ---------------------------------------------------------------- 인증 / 신원

    @Test @Order(1)
    void 비로그인_요청과_신원헤더_위조는_401() throws Exception {
        mvc.perform(get("/bff/v1/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/bff/v1/me").header("X-Auth-User-Id", "admin.kr").header("X-User-Roles", "SYSTEM_ADMIN"))
            .andExpect(status().isUnauthorized());
    }

    @Test @Order(2)
    void 역할헤더를_보내도_서버계산_역할만_적용된다() throws Exception {
        JsonNode me = json(get("/bff/v1/me").with(staffKr()).header("X-User-Roles", "SYSTEM_ADMIN"), 200);
        assertThat(me.get("userId").asText()).isEqualTo("staff.kr");
        assertThat(me.get("roles").toString()).doesNotContain("SYSTEM_ADMIN");
        assertThat(me.get("internalNetwork").asBoolean()).isFalse();
    }

    @Test @Order(3)
    void 겸직이_없는_법인_선택은_403() throws Exception {
        mvc.perform(get("/bff/v1/me").with(staffKr()).header("X-Active-Company", "VN")).andExpect(status().isForbidden());
    }

    @Test @Order(4)
    void CSRF_토큰없는_변경요청은_403() throws Exception {
        mvc.perform(post("/bff/v1/approvals/documents").with(staffKr())
                .contentType(MediaType.APPLICATION_JSON).content("{\"formId\":1,\"title\":\"x\"}"))
            .andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- 전자결재

    @Test @Order(10)
    void 결재선은_조직계층으로_계산되고_순서와_권한이_강제된다() throws Exception {
        // 설비투자 품의서(KR, CRITICAL, 최소 CONFIDENTIAL): DEPT_HEAD → ENTITY_HEAD
        JsonNode forms = json(get("/bff/v1/approvals/forms").with(staffKr()), 200);
        long capexId = formId(forms, "CAPEX_APPROVAL");

        // 양식 최소 보안등급보다 낮게 기안 불가
        json(postJson("/approvals/documents", Map.of("formId", capexId, "title", "t", "securityLevel", "PUBLIC")).with(staffKr()), 400);

        long docId = json(postJson("/approvals/documents",
            Map.of("formId", capexId, "title", "capex", "content", "c", "securityLevel", "CONFIDENTIAL")).with(staffKr()), 200)
            .get("docId").asLong();
        JsonNode doc = findDoc(json(get("/bff/v1/approvals/documents").with(staffKr()), 200), docId);
        assertThat(doc.get("steps").get(0).get("approver_user_id").asText()).isEqualTo("admin.kr");
        assertThat(doc.get("steps").get(1).get("approver_user_id").asText()).isEqualTo("ceo.kr");

        // 순서가 아닌 결재자(ceo.kr)는 처리 불가
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(ceoKr())), 403);
        // 요청 본문에 결재자 목록을 넣어도 무시된다
        json(postJson("/approvals/documents/" + docId + "/decision",
            Map.of("decisionType", "ARBITRARY", "approver_ids", List.of("staff.kr"))).with(internal(staffKr())), 403);
        // 다른 법인 사용자는 문서 존재 자체를 알 수 없다
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(staffVn())), 404);
        // CRITICAL 양식은 전결 불가
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "ARBITRARY")).with(internal(adminKr())), 403);

        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(adminKr())), 200);
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(adminKr())), 403);
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(ceoKr())), 200);
        // 완료 문서 재처리 차단
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "REJECT")).with(internal(ceoKr())), 409);
    }

    @Test @Order(16)
    void 결재_알림은_다음결재자와_기안자에게만_가고_대외비는_제목을_싣지_않는다() throws Exception {
        long capexId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "CAPEX_APPROVAL");
        long docId = json(postJson("/approvals/documents",
            Map.of("formId", capexId, "title", "secret-capex-title", "content", "c", "securityLevel", "CONFIDENTIAL")).with(staffKr()), 200)
            .get("docId").asLong();

        org.mockito.Mockito.clearInvocations(mailer);
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE", "comment", "secret-comment"))
            .with(internal(adminKr())), 200);
        assertMailsTo("ceo.kr@company.local"); // 다음 단계 결재자에게만

        org.mockito.Mockito.clearInvocations(mailer);
        json(postJson("/approvals/documents/" + docId + "/decision", Map.of("decisionType", "APPROVE")).with(internal(ceoKr())), 200);
        assertMailsTo("staff.kr@company.local"); // 최종 완료 → 기안자에게만

        // 일반 문서 반려도 기안자에게 가고, 제목은 그대로 실린다
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        long leaveDoc = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "leave-title")).with(staffKr()), 200)
            .get("docId").asLong();
        String approver = findDoc(json(get("/bff/v1/approvals/documents").with(staffKr()), 200), leaveDoc)
            .get("steps").get(0).get("approver_user_id").asText();
        org.mockito.Mockito.clearInvocations(mailer);
        json(postJson("/approvals/documents/" + leaveDoc + "/decision", Map.of("decisionType", "REJECT", "comment", "no"))
            .with(internal(user(approver, "EMPLOYEE", "admin.kr".equals(approver) ? "SYSTEM_ADMIN" : "EMPLOYEE"))), 200);
        List<String[]> mails = sentMails();
        assertThat(mails).hasSize(1);
        assertThat(mails.get(0)[0]).isEqualTo("staff.kr@company.local");
        assertThat(mails.get(0)[1]).contains("반려").contains("leave-title");
    }

    /** 이번 처리에서 보낸 알림이 정확히 이 수신자 한 명이고, 대외비 제목·의견이 실리지 않았는지 확인 */
    private void assertMailsTo(String recipient) {
        List<String[]> mails = sentMails();
        assertThat(mails).hasSize(1);
        assertThat(mails.get(0)[0]).isEqualTo(recipient);
        assertThat(mails.get(0)[1] + mails.get(0)[2]).doesNotContain("secret-capex-title").doesNotContain("secret-comment");
    }

    /** 알림 발송 호출 기록: [수신자, 제목, 본문] */
    private List<String[]> sentMails() {
        org.mockito.ArgumentCaptor<String> to = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> subject = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> body = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(mailer, org.mockito.Mockito.atLeast(0)).sendSilently(to.capture(), subject.capture(), body.capture());
        List<String[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < to.getAllValues().size(); i++) {
            out.add(new String[]{to.getAllValues().get(i), subject.getAllValues().get(i), body.getAllValues().get(i)});
        }
        return out;
    }

    // ---------------------------------------------------------------- 합의·참조·문서함

    private JsonNode box(String box, RequestPostProcessor who) throws Exception {
        return json(get("/bff/v1/approvals/documents").param("box", box).with(who), 200);
    }

    private static boolean contains(JsonNode docs, long docId) {
        for (JsonNode d : docs) if (d.get("doc_id").asLong() == docId) return true;
        return false;
    }

    private JsonNode decide(long docId, String type, RequestPostProcessor who, int expected) throws Exception {
        // 반려·반대는 사유가 필요하다
        Map<String, Object> body = "REJECT".equals(type) ? Map.of("decisionType", type, "comment", "사유") : Map.of("decisionType", type);
        return json(postJson("/approvals/documents/" + docId + "/decision", body).with(internal(who)), expected);
    }

    @Test @Order(17)
    void 양식의_합의는_결재_뒤에_진행되고_합의가_남으면_전결할수_없다() throws Exception {
        // 운영 그룹웨어처럼 "부서장 결재 → 법인장 합의" 순서의 양식 (KR, STANDARD)
        try (Connection c = ownerConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by) " +
                "VALUES (1, 'KR', 'KR_AGREEMENT_TEST', '합의 테스트', 'STANDARD', '{\"fields\":[\"title\",\"content\"]}', " +
                "'[{\"role\":\"DEPT_HEAD\"},{\"type\":\"AGREEMENT\",\"role\":\"ENTITY_HEAD\"}]', 'INTERNAL', 'SYSTEM')");
        }
        long formId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "KR_AGREEMENT_TEST");
        long docId = json(postJson("/approvals/documents", Map.of("formId", formId, "title", "agree-doc")).with(staffKr()), 200)
            .get("docId").asLong();
        JsonNode steps = findDoc(box("DRAFTED", staffKr()), docId).get("steps");
        assertThat(steps.get(0).get("step_type").asText()).isEqualTo("APPROVAL");
        assertThat(steps.get(0).get("approver_user_id").asText()).isEqualTo("admin.kr");
        assertThat(steps.get(1).get("step_type").asText()).isEqualTo("AGREEMENT");
        assertThat(steps.get(1).get("approver_user_id").asText()).isEqualTo("ceo.kr");

        // 문서함: 1단계 결재자는 결재 대기, 합의자는 결재 예정
        assertThat(contains(box("TODO", adminKr()), docId)).isTrue();
        assertThat(contains(box("UPCOMING", ceoKr()), docId)).isTrue();
        assertThat(contains(box("TODO", ceoKr()), docId)).isFalse();

        // 뒤에 합의가 남아 있으면 결재자가 전결로 끝낼 수 없다
        decide(docId, "ARBITRARY", adminKr(), 403);

        org.mockito.Mockito.clearInvocations(mailer);
        decide(docId, "APPROVE", adminKr(), 200);
        List<String[]> mails = sentMails();
        assertThat(mails).hasSize(1);
        assertThat(mails.get(0)[0]).isEqualTo("ceo.kr@company.local");
        assertThat(mails.get(0)[1]).startsWith("[합의 요청]");
        assertThat(contains(box("DECIDED", adminKr()), docId)).isTrue();
        assertThat(contains(box("TODO", ceoKr()), docId)).isTrue();

        // 합의 단계는 전결 불가, 합의하면 문서 완료
        decide(docId, "ARBITRARY", ceoKr(), 400);
        assertThat(decide(docId, "APPROVE", ceoKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        JsonNode done = findDoc(box("DRAFTED", staffKr()), docId);
        assertThat(done.get("status").asText()).isEqualTo("APPROVED");
        assertThat(done.get("steps").get(1).get("decision_status").asText()).isEqualTo("AGREED");
    }

    @Test @Order(18)
    void 기안자는_같은법인_재직자만_합의자로_추가하고_합의_반대는_반려된다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        // 타 법인 사용자·본인·이미 결재자인 사람·형식 오류는 거부
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "agreementUserIds", List.of("staff.vn"))).with(staffKr()), 422);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "agreementUserIds", List.of("staff.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "agreementUserIds", List.of("admin.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "agreementUserIds", "ceo.kr")).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x",
            "agreementUserIds", List.of("ceo.kr"), "referenceUserIds", List.of("ceo.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "referenceUserIds", List.of("staff.vn"))).with(staffKr()), 422);

        // 추가 합의는 양식 결재선(부서장) 뒤에 붙는다
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "leave-agree",
            "agreementUserIds", List.of("ceo.kr"))).with(staffKr()), 200).get("docId").asLong();
        JsonNode steps = findDoc(box("DRAFTED", staffKr()), docId).get("steps");
        assertThat(steps).hasSize(2);
        assertThat(steps.get(1).get("step_type").asText()).isEqualTo("AGREEMENT");
        assertThat(steps.get(1).get("approver_user_id").asText()).isEqualTo("ceo.kr");

        decide(docId, "APPROVE", adminKr(), 200);
        org.mockito.Mockito.clearInvocations(mailer);
        assertThat(decide(docId, "REJECT", ceoKr(), 200).get("stepStatus").asText()).isEqualTo("DISAGREED");
        JsonNode done = findDoc(box("DRAFTED", staffKr()), docId);
        assertThat(done.get("status").asText()).isEqualTo("REJECTED");
        assertThat(sentMails()).extracting(m -> m[0]).containsExactly("staff.kr@company.local");
    }

    @Test @Order(19)
    void 문서함은_관여한_문서만_보이고_참조자는_열람만_한다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        json(get("/bff/v1/approvals/documents").param("box", "EVERYTHING").with(staffKr()), 400);

        // 같은 법인이라도 관여하지 않은 문서는 목록에 나오지 않는다
        long privateDoc = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "private-leave")).with(staffKr()), 200)
            .get("docId").asLong();
        assertThat(contains(box("ALL", ceoKr()), privateDoc)).isFalse();
        assertThat(contains(box("ALL", staffVn()), privateDoc)).isFalse();

        // 참조자: 참조 문서함에 보이고 알림을 받지만 결재는 못 한다. 열면 읽음 처리
        long before = json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong();
        org.mockito.Mockito.clearInvocations(mailer);
        long refDoc = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "ref-leave",
            "referenceUserIds", List.of("ceo.kr"))).with(staffKr()), 200).get("docId").asLong();
        assertThat(sentMails()).extracting(m -> m[0] + "|" + m[1].substring(0, 7))
            .containsExactlyInAnyOrder("admin.kr@company.local|[결재 요청]", "ceo.kr@company.local|[결재 참조]");
        assertThat(contains(box("REFERENCE", ceoKr()), refDoc)).isTrue();
        assertThat(contains(box("TODO", ceoKr()), refDoc)).isFalse();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong()).isEqualTo(before + 1);
        decide(refDoc, "APPROVE", ceoKr(), 403);

        assertThat(json(postJson("/approvals/documents/" + refDoc + "/read", Map.of()).with(ceoKr()), 200).get("updated").asInt()).isEqualTo(1);
        assertThat(json(postJson("/approvals/documents/" + refDoc + "/read", Map.of()).with(ceoKr()), 200).get("updated").asInt()).isZero();
        // 참조자가 아닌 사람의 읽음 요청은 아무 행도 바꾸지 않는다
        assertThat(json(postJson("/approvals/documents/" + refDoc + "/read", Map.of()).with(adminKr()), 200).get("updated").asInt()).isZero();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong()).isEqualTo(before);
        // 참조 행은 결재 순서에 끼지 않는다: 부서장 승인 한 번으로 완료
        assertThat(decide(refDoc, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");

        // 대외비 문서는 관여자라도 사외망이면 목록에서 제목·내용이 가려진다
        long capexId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "CAPEX_APPROVAL");
        long secretDoc = json(postJson("/approvals/documents", Map.of("formId", capexId, "title", "secret-list-title",
            "content", "secret-body", "securityLevel", "CONFIDENTIAL")).with(staffKr()), 200).get("docId").asLong();
        JsonNode outside = findDoc(box("DRAFTED", staffKr()), secretDoc);
        assertThat(outside.get("masked").asBoolean()).isTrue();
        assertThat(outside.toString()).doesNotContain("secret-list-title").doesNotContain("secret-body");
        JsonNode inside = findDoc(box("DRAFTED", internal(staffKr())), secretDoc);
        assertThat(inside.get("masked").asBoolean()).isFalse();
        assertThat(inside.get("title").asText()).isEqualTo("secret-list-title");
    }

    @Test @Order(11)
    void 부서장_본인의_기안은_법인장으로_상향되고_자기결재가_없다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(adminKr()), 200), "LEAVE_REQ");
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "leave")).with(adminKr()), 200)
            .get("docId").asLong();
        JsonNode steps = findDoc(json(get("/bff/v1/approvals/documents").with(adminKr()), 200), docId).get("steps");
        assertThat(steps).hasSize(1);
        assertThat(steps.get(0).get("approver_user_id").asText()).isEqualTo("ceo.kr");
    }

    @Test @Order(12)
    void 결재자를_찾을수_없으면_기안을_거부한다() throws Exception {
        // VN 법인에는 ENTITY_HEAD가 없다 → 임의 결재자로 채우지 않고 422
        long vnForm = formId(json(get("/bff/v1/approvals/forms").with(staffVn()), 200), "VN_EXPENSE");
        json(postJson("/approvals/documents", Map.of("formId", vnForm, "title", "vn")).with(staffVn()), 422);
    }

    @Test @Order(13)
    void PDF_다운로드_허용과_거부가_모두_감사로그에_남는다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "pdf")).with(staffKr()), 200)
            .get("docId").asLong();
        // 사외망 + INTERNAL 문서: 서비스가 실제 보안등급으로 재판정해 거부 → DENY 기록
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(staffKr())).andExpect(status().isForbidden());
        // 사내망 + 기안자: 허용 → ALLOW 기록
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(staffKr()))).andExpect(status().isOk());

        assertThat(auditDecisions("resource_type = 'APPROVAL_DOC' AND resource_id = '" + docId + "' AND action_code = 'DOWNLOAD'"))
            .containsExactly("DENY", "ALLOW");
    }

    @Test @Order(51)
    void 관여하지_않은_같은_법인_사내망_사용자는_INTERNAL_결재_PDF를_받을_수_없다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "pdf-acl")).with(staffKr()), 200)
            .get("docId").asLong();
        // ceo.kr: 같은 법인·사내망이지만 결재선(admin.kr) 밖 → 거부와 DENY 감사
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(ceoKr()))).andExpect(status().isForbidden());
        // 결재자 admin.kr 은 허용
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(adminKr()))).andExpect(status().isOk());
        assertThat(auditDecisions("resource_type = 'APPROVAL_DOC' AND resource_id = '" + docId + "' AND action_code = 'DOWNLOAD'"))
            .containsExactly("DENY", "ALLOW");
    }

    @Test @Order(55)
    void 부서_기안_완료함은_같은_부서의_완료_문서만_보여주고_대외비는_가린다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(adminKr()), 200), "LEAVE_REQ");
        // admin.kr(IT 부서장) 기안 → ceo.kr 결재. staff.kr 은 같은 IT 부서지만 결재선 밖
        long internalDoc = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "dept-internal")).with(adminKr()), 200)
            .get("docId").asLong();
        long confidentialDoc = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "dept-secret",
            "securityLevel", "CONFIDENTIAL")).with(adminKr()), 200).get("docId").asLong();

        // 진행 중에는 부서함에 없고 PDF도 거부
        assertThat(contains(box("DEPT_DONE", staffKr()), internalDoc)).isFalse();
        mvc.perform(get("/bff/v1/approvals/documents/" + internalDoc + "/pdf").with(internal(staffKr()))).andExpect(status().isForbidden());

        decide(internalDoc, "APPROVE", ceoKr(), 200);
        decide(confidentialDoc, "APPROVE", ceoKr(), 200);

        // 완료 후: 같은 부서 staff.kr 에게 보이고 INTERNAL 은 PDF 허용, 대외비는 제목 가림 + PDF 거부
        JsonNode docs = box("DEPT_DONE", internal(staffKr()));
        assertThat(contains(docs, internalDoc)).isTrue();
        assertThat(findDoc(docs, confidentialDoc).get("title").asText()).isEqualTo("[대외비 문서]");
        mvc.perform(get("/bff/v1/approvals/documents/" + internalDoc + "/pdf").with(internal(staffKr()))).andExpect(status().isOk());
        mvc.perform(get("/bff/v1/approvals/documents/" + confidentialDoc + "/pdf").with(internal(staffKr()))).andExpect(status().isForbidden());
        // 다른 부서(HR) ceo.kr 의 부서함에는 없다 (결재자이지만 부서 문서가 아님)
        assertThat(contains(box("DEPT_DONE", ceoKr()), internalDoc)).isFalse();
    }

    @Test @Order(14)
    void 사외망에서도_PUBLIC_문서는_다운로드된다() throws Exception {
        // 이전에는 AOP 사전 검사가 보안등급을 INTERNAL로 가정해 PUBLIC 문서까지 막았다
        // 공개 등급 양식(KR)을 관리자가 추가한 뒤 PUBLIC 문서로 기안
        long publicForm = json(postJson("/admin/approval-forms", Map.of("formCode", "KR_PUBLIC_NOTICE", "formName", "공개 안내",
            "minSecurityLevel", "PUBLIC")).with(adminKr()), 200).get("formId").asLong();
        JsonNode created = json(postJson("/approvals/documents",
            Map.of("formId", publicForm, "title", "public", "securityLevel", "PUBLIC")).with(staffKr()), 200);
        mvc.perform(get("/bff/v1/approvals/documents/" + created.get("docId").asLong() + "/pdf").with(staffKr()))
            .andExpect(status().isOk());
    }

    @Test @Order(15)
    void 사전검사_거부도_central_audit_logs에_사유와_함께_남는다() throws Exception {
        mvc.perform(get("/bff/v1/admin/audit-logs").with(user("staff.vn", "EMPLOYEE"))).andExpect(status().isForbidden());
        try (Connection c = ownerConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT company_code, resource_type, action_code, detail_json->>'reason' FROM central_audit_logs " +
                 "WHERE actor_user_id = 'staff.vn' AND decision = 'DENY' ORDER BY audit_id DESC LIMIT 1")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("VN"); // 거부자의 활성 법인 범위로 기록 (법인 관리자만 조회)
            assertThat(rs.getString(2)).isEqualTo("APPROVAL_FORM");
            assertThat(rs.getString(3)).isEqualTo("ADMIN_MANAGE");
            assertThat(rs.getString(4)).isEqualTo("RBAC_ADMIN_REQUIRED");
        }
    }

    // ---------------------------------------------------------------- 게시판

    @Test @Order(20)
    void 비밀댓글은_작성자_게시글작성자_관리자만_본다() throws Exception {
        long boardId = boardId(json(get("/bff/v1/boards").with(staffKr()), 200), "KR_GENERAL");
        long postId = json(postJson("/boards/" + boardId + "/posts", Map.of("title", "p", "content", "x")).with(staffKr()), 200)
            .get("postId").asLong();
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "admin-secret", "isSecret", true)).with(adminKr()), 200);

        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200).get("comments").toString())
            .doesNotContain("admin-secret").contains("비밀 댓글입니다.");
        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(staffKr()), 200).get("comments").toString())
            .contains("admin-secret");

        // 타 법인 사용자의 댓글·읽음 처리, 존재하지 않는 게시글은 404
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "x")).with(staffVn()), 404);
        json(postJson("/boards/posts/" + postId + "/read", Map.of()).with(staffVn()), 404);
        json(postJson("/boards/posts/999999/comments", Map.of("content", "x")).with(staffKr()), 404);
    }

    @Test @Order(21)
    void 게시판_읽기쓰기_역할이_적용된다() throws Exception {
        long boardId = json(postJson("/admin/boards", Map.of("boardCode", "KR_LEADERS", "boardName", "leaders",
            "readRoles", List.of("DEPT_HEAD", "ENTITY_HEAD"), "writeRoles", List.of("ENTITY_HEAD"))).with(adminKr()), 200)
            .get("boardId").asLong();
        json(postJson("/admin/boards", Map.of("boardCode", "BAD", "boardName", "x", "readRoles", List.of("ROOT"))).with(adminKr()), 400);

        assertThat(json(get("/bff/v1/boards").with(staffKr()), 200).toString()).doesNotContain("KR_LEADERS");
        mvc.perform(get("/bff/v1/boards/" + boardId + "/posts").with(staffKr())).andExpect(status().isNotFound());
        json(postJson("/boards/" + boardId + "/posts", Map.of("title", "x")).with(staffKr()), 404);
        long leadPost = json(postJson("/boards/" + boardId + "/posts", Map.of("title", "lead")).with(ceoKr()), 200).get("postId").asLong();

        // 댓글도 write_roles 를 따른다: 읽기만 되는 부서장(관리자 역할 없이)은 403, 쓰기 역할(법인장)은 200
        RequestPostProcessor deptHeadOnly = user("admin.kr", "EMPLOYEE");
        json(get("/bff/v1/boards/posts/" + leadPost).with(deptHeadOnly), 200);
        json(postJson("/boards/posts/" + leadPost + "/comments", Map.of("content", "x")).with(deptHeadOnly), 403);
        json(postJson("/boards/posts/" + leadPost + "/comments", Map.of("content", "ok")).with(ceoKr()), 200);
    }

    @Test @Order(22)
    void 일반직원은_관리기능을_쓸수없고_관리자도_타법인은_불가() throws Exception {
        json(postJson("/admin/boards", Map.of("boardCode", "X", "boardName", "x")).with(staffKr()), 403);
        mvc.perform(get("/bff/v1/admin/audit-logs").with(staffKr())).andExpect(status().isForbidden());
        json(postJson("/admin/boards", Map.of("boardCode", "VN_X", "boardName", "x", "companyCode", "VN")).with(adminKr()), 403);
        // IdP의 접미사 없는 HR_ADMIN은 법인 관리자 권한이 되지 않는다
        json(postJson("/admin/boards", Map.of("boardCode", "HR_X", "boardName", "x")).with(user("staff.kr", "EMPLOYEE", "HR_ADMIN")), 403);
        json(postJson("/admin/boards", Map.of("boardCode", "HR_KR", "boardName", "x")).with(user("staff.kr", "EMPLOYEE", "HR_ADMIN_KR")), 200);
    }

    // ---------------------------------------------------------------- 게시판 첨부파일

    private static final byte[] PDF_BYTES = "%PDF-1.4\n% test only\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private MockHttpServletRequestBuilder upload(long postId, String fileName, byte[] content) {
        return multipart("/bff/v1/boards/posts/" + postId + "/attachments")
            .file(new MockMultipartFile("file", fileName, "application/octet-stream", content))
            .with(csrf());
    }

    private long krGeneralPost(RequestPostProcessor who, String securityLevel) throws Exception {
        long boardId = boardId(json(get("/bff/v1/boards").with(who), 200), "KR_GENERAL");
        return json(postJson("/boards/" + boardId + "/posts", Map.of("title", "att-" + securityLevel, "content", "x",
            "securityLevel", securityLevel)).with(who), 200).get("postId").asLong();
    }

    @Test @Order(23)
    void 첨부_업로드는_작성자만_허용형식만_가능하고_등급은_게시글을_따른다() throws Exception {
        long postId = krGeneralPost(staffKr(), "INTERNAL");

        // 요청에 PUBLIC을 넣어도 게시글 등급(INTERNAL)을 따른다
        JsonNode up = json(upload(postId, "보고서.pdf", PDF_BYTES).param("securityLevel", "PUBLIC").with(staffKr()), 200);
        assertThat(up.get("securityLevel").asText()).isEqualTo("INTERNAL");

        json(upload(postId, "x.pdf", PDF_BYTES).with(ceoKr()), 403);          // 작성자가 아님
        json(upload(postId, "x.pdf", PDF_BYTES).with(staffVn()), 404);        // 타 법인
        json(upload(postId, "run.exe", "MZ".getBytes()).with(staffKr()), 400); // 확장자 화이트리스트
        json(upload(postId, "fake.pdf", "MZ\u0090\u0000".getBytes()).with(staffKr()), 400); // 확장자만 바꾼 파일
        json(upload(postId, "page.html", "<script>".getBytes()).with(staffKr()), 400);
        json(upload(postId, "", PDF_BYTES).with(staffKr()), 400);
        mvc.perform(multipart("/bff/v1/boards/posts/" + postId + "/attachments")
                .file(new MockMultipartFile("file", "x.pdf", "application/pdf", PDF_BYTES)).with(staffKr()))
            .andExpect(status().isForbidden()); // CSRF 토큰 없음

        // 목록에는 메타데이터만 나오고 저장 키는 노출되지 않는다
        String posts = json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200).toString();
        assertThat(posts).contains("보고서.pdf").doesNotContain("stored_key");
    }

    @Test @Order(24)
    void 첨부_다운로드는_DB_보안등급으로_재판정되고_허용거부가_감사로그에_남는다() throws Exception {
        long postId = krGeneralPost(staffKr(), "INTERNAL");
        long fileId = json(upload(postId, "plan.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();

        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(ceoKr())).andExpect(status().isForbidden()); // 사외망 INTERNAL
        byte[] body = mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(internal(ceoKr())))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "application/pdf"))
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andReturn().getResponse().getContentAsByteArray();
        assertThat(body).isEqualTo(PDF_BYTES);

        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(internal(staffVn()))).andExpect(status().isNotFound());
        assertThat(auditDecisions("resource_type = 'BOARD_ATTACHMENT' AND action_code = 'DOWNLOAD' AND resource_id = '" + fileId + "'"))
            .containsExactly("DENY", "ALLOW");

        // PUBLIC 게시글의 첨부는 사외망에서도 받을 수 있다
        long publicPost = krGeneralPost(staffKr(), "PUBLIC");
        long publicFile = json(upload(publicPost, "notice.txt", "hello".getBytes()).with(staffKr()), 200).get("fileId").asLong();
        mvc.perform(get("/bff/v1/boards/attachments/" + publicFile).with(ceoKr()))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("text/plain")));
    }

    @Test @Order(25)
    void 대외비_첨부는_조건밖에서_파일명도_가리고_다운로드를_막는다() throws Exception {
        long postId = krGeneralPost(staffKr(), "CONFIDENTIAL");
        long fileId = json(upload(postId, "인수합병_계획.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();

        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200).toString())
            .doesNotContain("인수합병_계획.pdf").contains("[대외비 첨부파일]");
        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(internal(ceoKr())), 200).toString())
            .contains("인수합병_계획.pdf");

        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(ceoKr())).andExpect(status().isForbidden());
        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(internal(ceoKr()))).andExpect(status().isOk());

        // 대외비 글의 댓글: 조건 안(사내망)에서만 쓰고 보며, 조건 밖에서는 내용을 가린다
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "합병가는_주당_만원")).with(internal(ceoKr())), 200);
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "x")).with(ceoKr()), 403);
        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200).get("comments").toString())
            .doesNotContain("합병가는_주당_만원").contains("[대외비 댓글]");
        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(internal(ceoKr())), 200).get("comments").toString())
            .contains("합병가는_주당_만원");
    }

    // ---------------------------------------------------------------- 게시판 목록/검색/조회수/수정/삭제/공유

    private MockHttpServletRequestBuilder putJson(String path, Object body) throws Exception {
        return put("/bff/v1" + path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body));
    }

    private long boardIdOf(String code, RequestPostProcessor who) throws Exception {
        return boardId(json(get("/bff/v1/boards").with(who), 200), code);
    }

    private long newPost(long boardId, String title, String content, String level, RequestPostProcessor who) throws Exception {
        return json(postJson("/boards/" + boardId + "/posts", Map.of("title", title, "content", content, "securityLevel", level)).with(who), 200)
            .get("postId").asLong();
    }

    /** 목록 조회. params는 key,value 쌍 */
    private MockHttpServletRequestBuilder listReq(long boardId, RequestPostProcessor who, String... params) {
        MockHttpServletRequestBuilder req = get("/bff/v1/boards/" + boardId + "/posts").with(who);
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        return req;
    }

    private static JsonNode item(JsonNode page, long postId) {
        for (JsonNode p : page.get("items")) if (p.get("post_id").asLong() == postId) return p;
        return null;
    }

    private static String uniq() {
        String s = Long.toString(System.nanoTime(), 36);
        return s.substring(Math.max(0, s.length() - 8));
    }

    private static String dbString(String sql) throws SQLException {
        try (Connection c = ownerConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test @Order(40)
    void 게시글_목록은_페이지_크기와_검색조건을_검증한다() throws Exception {
        long boardId = boardIdOf("KR_GENERAL", staffKr());
        String tag = "pg" + uniq();
        for (int i = 0; i < 25; i++) newPost(boardId, tag + "-" + i, "x", "INTERNAL", staffKr());

        JsonNode p1 = json(listReq(boardId, staffKr(), "q", tag, "size", "20", "page", "1"), 200);
        assertThat(p1.get("items")).hasSize(20);
        assertThat(p1.get("total").asInt()).isEqualTo(25);
        assertThat(p1.get("page").asInt()).isEqualTo(1);
        assertThat(p1.get("size").asInt()).isEqualTo(20);
        assertThat(p1.get("items").get(0).has("content_html")).isFalse(); // 목록에는 본문이 없다
        JsonNode p2 = json(listReq(boardId, staffKr(), "q", tag, "size", "20", "page", "2"), 200);
        assertThat(p2.get("items")).hasSize(5);
        assertThat(json(listReq(boardId, staffKr(), "size", "20"), 200).get("total").asInt()).isGreaterThanOrEqualTo(25);

        mvc.perform(listReq(boardId, staffKr(), "size", "15")).andExpect(status().isBadRequest());
        mvc.perform(listReq(boardId, staffKr(), "page", "0")).andExpect(status().isBadRequest());
        mvc.perform(listReq(boardId, staffKr(), "field", "FOO")).andExpect(status().isBadRequest());
        mvc.perform(listReq(boardId, staffKr(), "q", "a".repeat(101))).andExpect(status().isBadRequest());
        mvc.perform(listReq(boardId, staffKr(), "from", "2026-13-45")).andExpect(status().isBadRequest());
    }

    @Test @Order(41)
    void 검색은_제목_작성자로_찾고_대외비_본문은_권한없는_조회자에게_오라클이_되지_않는다() throws Exception {
        long boardId = boardIdOf("KR_GENERAL", staffKr());
        String tag = "sr" + uniq();
        long titleHit = newPost(boardId, "title-" + tag, "body", "INTERNAL", staffKr());
        long secretByContent = newPost(boardId, "plain-" + uniq(), "secret-" + tag, "CONFIDENTIAL", staffKr());
        long secretByTitle = newPost(boardId, "conf-title-" + tag, "zzz", "CONFIDENTIAL", staffKr());
        long internalByContent = newPost(boardId, "plain-" + uniq(), "open-" + tag, "INTERNAL", staffKr());

        // 제목 검색 (대외비 글의 제목은 그대로 검색된다)
        JsonNode byTitle = json(listReq(boardId, ceoKr(), "q", tag, "field", "TITLE"), 200);
        assertThat(item(byTitle, titleHit)).isNotNull();
        assertThat(item(byTitle, secretByTitle)).isNotNull();
        assertThat(item(byTitle, internalByContent)).isNull();

        // 작성자 검색 (부분 일치)
        assertThat(item(json(listReq(boardId, ceoKr(), "q", "staff.k", "field", "AUTHOR", "size", "80"), 200), titleHit)).isNotNull();
        assertThat(item(json(listReq(boardId, ceoKr(), "q", "ceo.kr", "field", "AUTHOR", "size", "80"), 200), titleHit)).isNull();

        // 제목+내용: 사외망(대외비 열람 불가)에서는 대외비 본문 일치가 걸러지고, 사내망에서는 보인다
        JsonNode outside = json(listReq(boardId, ceoKr(), "q", tag, "size", "80"), 200);
        assertThat(item(outside, titleHit)).isNotNull();
        assertThat(item(outside, internalByContent)).isNotNull();
        assertThat(item(outside, secretByTitle)).isNotNull();
        assertThat(item(outside, secretByContent)).isNull();
        JsonNode inside = json(listReq(boardId, internal(ceoKr()), "q", tag, "size", "80"), 200);
        assertThat(item(inside, secretByContent)).isNotNull();
    }

    @Test @Order(42)
    void 상세_조회는_조회수와_읽음을_올리고_목록에_댓글_첨부_개수가_반영된다() throws Exception {
        long boardId = boardIdOf("KR_GENERAL", staffKr());
        String tag = "vw" + uniq();
        long postId = newPost(boardId, tag, "x", "INTERNAL", staffKr());
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "c1")).with(ceoKr()), 200);
        json(upload(postId, "a.pdf", PDF_BYTES).with(staffKr()), 200);

        assertThat(item(json(listReq(boardId, staffKr(), "q", tag), 200), postId).get("view_count").asInt()).isZero();
        JsonNode d1 = json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200);
        JsonNode d2 = json(get("/bff/v1/boards/posts/" + postId).with(ceoKr()), 200);
        assertThat(d2.get("view_count").asInt()).isEqualTo(d1.get("view_count").asInt() + 1);
        assertThat(d2.get("view_count").asInt()).isEqualTo(2);
        assertThat(d2.get("readCount").asInt()).isGreaterThanOrEqualTo(1);

        JsonNode it = item(json(listReq(boardId, staffKr(), "q", tag), 200), postId);
        assertThat(it.get("view_count").asInt()).isEqualTo(2);
        assertThat(it.get("comment_count").asInt()).isEqualTo(1);
        assertThat(it.get("attachment_count").asInt()).isEqualTo(1);
        json(get("/bff/v1/boards/posts/999999").with(staffKr()), 404);
    }

    @Test @Order(43)
    void 게시글_수정은_작성자만_가능하고_등급상향은_첨부에도_적용된다() throws Exception {
        long boardId = boardIdOf("KR_GENERAL", staffKr());
        String tag = "ed" + uniq();
        long postId = newPost(boardId, tag, "old", "INTERNAL", staffKr());
        long fileId = json(upload(postId, "e.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();

        json(putJson("/boards/posts/" + postId, Map.of("title", tag + "-x", "content", "n", "securityLevel", "INTERNAL")).with(ceoKr()), 403);
        json(putJson("/boards/posts/" + postId, Map.of("title", "  ", "content", "n", "securityLevel", "INTERNAL")).with(staffKr()), 400);
        json(putJson("/boards/posts/" + postId, Map.of("title", "t", "content", "n", "securityLevel", "INTERNAL")).with(staffVn()), 404);

        json(putJson("/boards/posts/" + postId, Map.of("title", tag + "-new", "content", "n", "securityLevel", "CONFIDENTIAL")).with(staffKr()), 200);
        assertThat(item(json(listReq(boardId, staffKr(), "q", tag + "-new"), 200), postId).get("title").asText()).isEqualTo(tag + "-new");
        assertThat(dbString("SELECT security_level FROM board_attachments WHERE file_id = " + fileId)).isEqualTo("CONFIDENTIAL");
        // 등급이 올라간 첨부는 사외망에서 받을 수 없다
        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(ceoKr())).andExpect(status().isForbidden());

        // 사외망에서는 대외비 글을 가림 본문으로 덮어쓰거나 등급을 내릴 수 없다
        json(putJson("/boards/posts/" + postId, Map.of("title", tag + "-down", "content", "masked", "securityLevel", "INTERNAL")).with(staffKr()), 403);
        mvc.perform(delete("/bff/v1/boards/posts/" + postId).with(csrf()).with(staffKr())).andExpect(status().isForbidden());
        assertThat(dbString("SELECT security_level || '|' || content_html FROM board_posts WHERE post_id = " + postId)).isEqualTo("CONFIDENTIAL|n");
        assertThat(json(get("/bff/v1/boards/posts/" + postId).with(staffKr()), 200).get("can_edit").asBoolean()).isFalse();
        // 본문 누락은 400 (빈 본문으로 덮어쓰지 않음)
        long post2 = newPost(boardId, tag + "b", "keep", "INTERNAL", staffKr());
        json(putJson("/boards/posts/" + post2, Map.of("title", "t")).with(staffKr()), 400);
    }

    @Test @Order(44)
    void 게시글_삭제는_소프트삭제이고_모든_경로에서_사라진다() throws Exception {
        long boardId = boardIdOf("KR_GENERAL", staffKr());
        String tag = "dl" + uniq();
        long postId = newPost(boardId, tag, "x", "INTERNAL", staffKr());
        long fileId = json(upload(postId, "d.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();
        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(internal(ceoKr()))).andExpect(status().isOk());

        mvc.perform(delete("/bff/v1/boards/posts/" + postId).with(csrf()).with(ceoKr())).andExpect(status().isForbidden());
        assertThat(item(json(listReq(boardId, staffKr(), "q", tag), 200), postId)).isNotNull();

        json(delete("/bff/v1/boards/posts/" + postId).with(csrf()).with(staffKr()), 200);
        assertThat(item(json(listReq(boardId, staffKr(), "q", tag), 200), postId)).isNull();
        json(get("/bff/v1/boards/posts/" + postId).with(staffKr()), 404);
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "x")).with(staffKr()), 404);
        mvc.perform(get("/bff/v1/boards/attachments/" + fileId).with(internal(staffKr()))).andExpect(status().isNotFound());

        // 행은 남고 삭제 표시만 된다
        assertThat(dbString("SELECT deleted_by FROM board_posts WHERE post_id = " + postId + " AND deleted_at_utc IS NOT NULL"))
            .isEqualTo("staff.kr");
    }

    @Test @Order(45)
    void 공유_게시판은_소유법인과_공유법인이_읽고_글은_작성자_법인에_귀속된다() throws Exception {
        JsonNode vnBoards = json(get("/bff/v1/boards").with(staffVn()), 200);
        long erp = boardId(vnBoards, "ERP_REQUEST");
        for (JsonNode b : vnBoards) {
            if ("ERP_REQUEST".equals(b.get("board_code").asText())) {
                assertThat(b.get("shared").asBoolean()).isTrue();
                assertThat(b.get("shared_companies").toString()).contains("VN").contains("CN").contains("ID");
            }
        }
        for (JsonNode b : json(get("/bff/v1/boards").with(staffKr()), 200)) {
            if ("ERP_REQUEST".equals(b.get("board_code").asText())) assertThat(b.get("shared").asBoolean()).isFalse();
        }

        String tag = "sh" + uniq();
        long postId = newPost(erp, tag, "vn body", "INTERNAL", staffVn());
        assertThat(dbString("SELECT company_code FROM board_posts WHERE post_id = " + postId)).isEqualTo("VN");
        json(postJson("/boards/posts/" + postId + "/comments", Map.of("content", "vn-comment")).with(staffVn()), 200);

        assertThat(item(json(listReq(erp, staffKr(), "q", tag), 200), postId)).isNotNull();
        JsonNode detail = json(get("/bff/v1/boards/posts/" + postId).with(staffKr()), 200);
        assertThat(detail.get("comments").toString()).contains("vn-comment");
        assertThat(detail.get("can_edit").asBoolean()).isFalse();
        json(putJson("/boards/posts/" + postId, Map.of("title", "hack", "content", "x", "securityLevel", "INTERNAL")).with(staffKr()), 403);
        json(putJson("/boards/posts/" + postId, Map.of("title", tag + "-v2", "content", "x", "securityLevel", "INTERNAL")).with(staffVn()), 200);

        // KR 전용 게시판의 글은 VN에서 보이지 않는다
        long krPost = newPost(boardIdOf("KR_GENERAL", staffKr()), "kr-only-" + tag, "x", "INTERNAL", staffKr());
        json(get("/bff/v1/boards/posts/" + krPost).with(staffVn()), 404);
    }

    @Test @Order(46)
    void 게시판_생성시_공유법인은_검증되고_저장된다() throws Exception {
        String code = "KRS_" + uniq().toUpperCase().replaceAll("[^A-Z0-9]", "X");
        json(postJson("/admin/boards", Map.of("boardCode", code + "A", "boardName", "x", "sharedCompanies", "VN")).with(adminKr()), 400);
        json(postJson("/admin/boards", Map.of("boardCode", code + "B", "boardName", "x", "sharedCompanies", List.of("ZZ"))).with(adminKr()), 400);
        json(postJson("/admin/boards", Map.of("boardCode", code + "C", "boardName", "x", "sharedCompanies", List.of("KR"))).with(adminKr()), 400);
        json(postJson("/admin/boards", Map.of("boardCode", code + "D", "boardName", "x", "companyCode", "ALL", "sharedCompanies", List.of("VN")))
            .with(adminKr()), 400);

        JsonNode ok = json(postJson("/admin/boards", Map.of("boardCode", code, "boardName", "x", "sharedCompanies", List.of("VN", "CN"))).with(adminKr()), 200);
        assertThat(ok.get("sharedCompanies").toString()).contains("VN").contains("CN");
        assertThat(dbString("SELECT COUNT(*) FROM board_shared_companies WHERE board_id = " + ok.get("boardId").asLong())).isEqualTo("2");
        // 실패한 요청은 게시판을 만들지 않는다
        assertThat(dbString("SELECT board_id FROM board_masters WHERE board_code IN ('" + code + "A','" + code + "B','" + code + "C','" + code + "D')")).isNull();
    }

    // ---------------------------------------------------------------- 임시 저장·긴급·열람자

    @Test @Order(47)
    void 임시저장_문서는_기안자만_이어서_상신하고_상신하면_문서번호가_붙는다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        long tempBefore = json(get("/bff/v1/approvals/inbox/counts").with(staffKr()), 200).get("temp").asLong();

        org.mockito.Mockito.clearInvocations(mailer);
        JsonNode created = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "draft-1", "content", "",
            "saveAsDraft", true)).with(staffKr()), 200);
        long docId = created.get("docId").asLong();
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("docNo").isNull()).isTrue();
        assertThat(sentMails()).isEmpty();

        assertThat(contains(box("TEMP", staffKr()), docId)).isTrue();
        assertThat(contains(box("DRAFTED", staffKr()), docId)).isFalse();
        assertThat(contains(box("ALL", staffKr()), docId)).isFalse();
        assertThat(contains(box("TODO", adminKr()), docId)).isFalse();
        assertThat(contains(box("ALL", adminKr()), docId)).isFalse();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(staffKr()), 200).get("temp").asLong()).isEqualTo(tempBefore + 1);

        // 임시 저장 수정
        JsonNode updated = json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "draft-2", "content", "body",
            "saveAsDraft", true)).with(staffKr()), 200);
        assertThat(updated.get("status").asText()).isEqualTo("DRAFT");
        assertThat(findDoc(box("TEMP", staffKr()), docId).get("title").asText()).isEqualTo("draft-2");

        // 기안자가 아니면 문서 존재를 알 수 없다
        json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "hijack", "content", "x")).with(internal(ceoKr())), 404);
        json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "hijack", "content", "x")).with(internal(adminKr())), 404);

        // 상신: 같은 docId, 문서번호·결재선·알림 생성
        org.mockito.Mockito.clearInvocations(mailer);
        JsonNode submitted = json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "draft-3", "content", "body"))
            .with(staffKr()), 200);
        assertThat(submitted.get("docId").asLong()).isEqualTo(docId);
        assertThat(submitted.get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(submitted.get("docNo").asText()).matches("^KR-\\d{4}-\\d{6}$");
        assertThat(sentMails()).extracting(m -> m[0]).containsExactly("admin.kr@company.local");

        JsonNode row = findDoc(box("DRAFTED", staffKr()), docId);
        assertThat(row.get("doc_no").asText()).isEqualTo(submitted.get("docNo").asText());
        assertThat(row.get("steps").get(0).get("approver_user_id").asText()).isEqualTo("admin.kr");
        assertThat(contains(box("TEMP", staffKr()), docId)).isFalse();
        assertThat(contains(box("TODO", adminKr()), docId)).isTrue();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(staffKr()), 200).get("temp").asLong()).isEqualTo(tempBefore);

        // 상신된 문서는 다시 수정·삭제할 수 없다
        json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "again", "content", "x", "saveAsDraft", true)).with(staffKr()), 409);
        json(deleteReq("/approvals/documents/" + docId).with(staffKr()), 409);
    }

    @Test @Order(48)
    void 임시저장_삭제는_기안자만_하고_목록에서_사라진다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "draft-del", "content", "",
            "saveAsDraft", true)).with(staffKr()), 200).get("docId").asLong();

        json(deleteReq("/approvals/documents/" + docId).with(internal(ceoKr())), 404);
        assertThat(contains(box("TEMP", staffKr()), docId)).isTrue();

        JsonNode del = json(deleteReq("/approvals/documents/" + docId).with(staffKr()), 200);
        assertThat(del.get("status").asText()).isEqualTo("DISCARDED");
        assertThat(contains(box("TEMP", staffKr()), docId)).isFalse();
        assertThat(contains(box("ALL", staffKr()), docId)).isFalse();
        assertThat(contains(box("DRAFTED", staffKr()), docId)).isFalse();
        json(deleteReq("/approvals/documents/" + docId).with(staffKr()), 409);
        json(putJson("/approvals/documents/" + docId, Map.of("formId", leaveId, "title", "x", "content", "x")).with(staffKr()), 409);
    }

    @Test @Order(49)
    void 열람자는_결재_완료_뒤에만_문서를_보고_완료_알림을_받는다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        // 결재선(부서장 admin.kr) 밖의 같은 법인 재직자 ceo.kr 을 열람자로 지정
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x",
            "referenceUserIds", List.of("ceo.kr"), "viewerUserIds", List.of("ceo.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "viewerUserIds", List.of("staff.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "viewerUserIds", List.of("admin.kr"))).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "x", "viewerUserIds", List.of("staff.vn"))).with(staffKr()), 422);

        long before = json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong();
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "viewer-leave",
            "viewerUserIds", List.of("ceo.kr"))).with(staffKr()), 200).get("docId").asLong();

        // 진행 중에는 열람자에게 어디에도 보이지 않는다
        assertThat(contains(box("REFERENCE", ceoKr()), docId)).isFalse();
        assertThat(contains(box("ALL", ceoKr()), docId)).isFalse();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong()).isEqualTo(before);
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(ceoKr()))).andExpect(status().isForbidden());
        assertThat(json(postJson("/approvals/documents/" + docId + "/read", Map.of()).with(ceoKr()), 200).get("updated").asInt()).isZero();

        org.mockito.Mockito.clearInvocations(mailer);
        assertThat(decide(docId, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        assertThat(sentMails()).anySatisfy(m -> {
            assertThat(m[0]).isEqualTo("ceo.kr@company.local");
            assertThat(m[1]).startsWith("[결재 열람]").contains("viewer-leave");
        });

        // 완료 후: 참조/열람 문서함에 보이고 VIEWER 단계가 포함된다
        JsonNode row = findDoc(box("REFERENCE", ceoKr()), docId);
        boolean hasViewer = false;
        for (JsonNode s : row.get("steps")) if ("VIEWER".equals(s.get("step_type").asText())) hasViewer = true;
        assertThat(hasViewer).isTrue();
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong()).isEqualTo(before + 1);
        assertThat(json(postJson("/approvals/documents/" + docId + "/read", Map.of()).with(ceoKr()), 200).get("updated").asInt()).isEqualTo(1);
        assertThat(json(get("/bff/v1/approvals/inbox/counts").with(ceoKr()), 200).get("referenceUnread").asLong()).isEqualTo(before);
        decide(docId, "APPROVE", ceoKr(), 409); // 열람자는 결재 불가 (완료 문서)
        mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(ceoKr()))).andExpect(status().isOk());
    }

    @Test @Order(50)
    void 긴급_문서는_목록에_표시되고_요청_메일_제목에_긴급이_붙는다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        org.mockito.Mockito.clearInvocations(mailer);
        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "urgent-leave", "urgent", true)).with(staffKr()), 200)
            .get("docId").asLong();
        assertThat(findDoc(box("DRAFTED", staffKr()), docId).get("is_urgent").asBoolean()).isTrue();
        assertThat(sentMails()).hasSize(1).allSatisfy(m -> {
            assertThat(m[0]).isEqualTo("admin.kr@company.local");
            assertThat(m[1]).startsWith("[긴급] ").contains("[결재 요청]");
        });

        long normal = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "normal-leave")).with(staffKr()), 200).get("docId").asLong();
        assertThat(findDoc(box("DRAFTED", staffKr()), normal).get("is_urgent").asBoolean()).isFalse();
    }

    // ---------------------------------------------------------------- 결재 첨부파일

    private MockHttpServletRequestBuilder approvalUpload(long docId, String fileName, byte[] content) {
        return multipart("/bff/v1/approvals/documents/" + docId + "/attachments")
            .file(new MockMultipartFile("file", fileName, "application/octet-stream", content))
            .with(csrf());
    }

    /** staff.kr 의 LEAVE_REQ 임시 저장 문서 (결재선 admin.kr 단일) */
    private long leaveDraft(String title, String securityLevel) throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        return json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", title, "content", "",
            "securityLevel", securityLevel, "saveAsDraft", true)).with(staffKr()), 200).get("docId").asLong();
    }

    private void submitDraft(long docId, String title, String securityLevel, Object... extra) throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        java.util.Map<String, Object> body = new java.util.HashMap<>(Map.of("formId", leaveId, "title", title, "content", "x",
            "securityLevel", securityLevel));
        for (int i = 0; i < extra.length; i += 2) body.put((String) extra[i], extra[i + 1]);
        json(putJson("/approvals/documents/" + docId, body).with(staffKr()), 200);
    }

    @Test @Order(52)
    void 결재_첨부는_임시저장_기안자만_올리고_지우며_상신하면_잠긴다() throws Exception {
        long docId = leaveDraft("att-draft", "INTERNAL");

        JsonNode up = json(approvalUpload(docId, "계획서.pdf", PDF_BYTES).with(staffKr()), 200);
        assertThat(up.get("originalName").asText()).isEqualTo("계획서.pdf");
        assertThat(up.get("fileSizeBytes").asLong()).isEqualTo(PDF_BYTES.length);
        long fileId = up.get("fileId").asLong();

        JsonNode atts = findDoc(box("TEMP", staffKr()), docId).get("attachments");
        assertThat(atts).hasSize(1);
        assertThat(atts.get(0).get("file_id").asLong()).isEqualTo(fileId);
        assertThat(atts.get(0).get("original_name").asText()).isEqualTo("계획서.pdf");
        assertThat(atts.get(0).toString()).doesNotContain("stored_key");

        // 기안자가 아니면 문서·파일 존재를 알 수 없다
        json(approvalUpload(docId, "x.pdf", PDF_BYTES).with(internal(ceoKr())), 404);
        json(deleteReq("/approvals/attachments/" + fileId).with(internal(ceoKr())), 404);
        json(approvalUpload(999999999L, "x.pdf", PDF_BYTES).with(staffKr()), 404);

        // 형식 검증 (게시판과 동일)
        json(approvalUpload(docId, "run.exe", "MZ".getBytes()).with(staffKr()), 400);
        json(approvalUpload(docId, "fake.pdf", "MZ\u0090\u0000".getBytes()).with(staffKr()), 400);
        assertThat(findDoc(box("TEMP", staffKr()), docId).get("attachments")).hasSize(1);

        // 임시 저장 중에는 기안자가 삭제 가능
        long second = json(approvalUpload(docId, "b.txt", "hello".getBytes()).with(staffKr()), 200).get("fileId").asLong();
        assertThat(json(deleteReq("/approvals/attachments/" + second).with(staffKr()), 200).get("deleted").asBoolean()).isTrue();
        assertThat(findDoc(box("TEMP", staffKr()), docId).get("attachments")).hasSize(1);
        json(deleteReq("/approvals/attachments/" + second).with(staffKr()), 404);

        // 상신 후에는 추가·삭제 불가
        submitDraft(docId, "att-submitted", "INTERNAL");
        json(approvalUpload(docId, "late.pdf", PDF_BYTES).with(staffKr()), 409);
        json(deleteReq("/approvals/attachments/" + fileId).with(staffKr()), 409);
        assertThat(findDoc(box("DRAFTED", staffKr()), docId).get("attachments")).hasSize(1);
    }

    @Test @Order(53)
    void 결재_첨부_다운로드는_참여자만_문서등급으로_판정되고_거부가_감사로그에_남는다() throws Exception {
        long docId = leaveDraft("att-download", "INTERNAL");
        long fileId = json(approvalUpload(docId, "plan.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();
        submitDraft(docId, "att-download", "INTERNAL");

        byte[] body = mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(staffKr())))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andReturn().getResponse().getContentAsByteArray();
        assertThat(body).isEqualTo(PDF_BYTES);
        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(adminKr()))).andExpect(status().isOk()); // 결재자

        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(ceoKr()))).andExpect(status().isForbidden()); // 비참여자
        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(staffKr())).andExpect(status().isForbidden());         // 사외망 INTERNAL
        mvc.perform(get("/bff/v1/approvals/attachments/999999999").with(internal(staffKr()))).andExpect(status().isNotFound());
        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(staffVn()))).andExpect(status().isNotFound()); // 타 법인

        assertThat(auditDecisions("resource_type = 'APPROVAL_ATTACHMENT' AND action_code = 'DOWNLOAD' AND resource_id = '" + fileId + "'"))
            .contains("DENY", "ALLOW").endsWith("DENY");
    }

    @Test @Order(54)
    void 결재_첨부는_열람자에게_결재_완료_뒤에만_내려간다() throws Exception {
        long docId = leaveDraft("att-viewer", "INTERNAL");
        long fileId = json(approvalUpload(docId, "view.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();
        submitDraft(docId, "att-viewer", "INTERNAL", "viewerUserIds", List.of("ceo.kr"));

        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(ceoKr()))).andExpect(status().isForbidden());
        assertThat(decide(docId, "APPROVE", adminKr(), 200).get("status").asText()).isEqualTo("APPROVED");
        mvc.perform(get("/bff/v1/approvals/attachments/" + fileId).with(internal(ceoKr()))).andExpect(status().isOk());
        assertThat(findDoc(box("REFERENCE", ceoKr()), docId).get("attachments")).hasSize(1);
    }

    // ---------------------------------------------------------------- 전자서명

    @Test @Order(26)
    void 전자서명은_검증된_이미지만_저장되고_본인_것만_조회된다() throws Exception {
        String good = com.groupware.runtime.approval.SignatureImageValidatorTest.dataUrl("image/png",
            com.groupware.runtime.approval.SignatureImageValidatorTest.image("png", 300, 120, true));
        String blank = com.groupware.runtime.approval.SignatureImageValidatorTest.dataUrl("image/png",
            com.groupware.runtime.approval.SignatureImageValidatorTest.image("png", 300, 120, false));

        json(postJson("/approvals/signatures", Map.of("imageBase64", "javascript:alert(1)")).with(staffKr()), 400);
        json(postJson("/approvals/signatures", Map.of("imageBase64", "data:image/svg+xml;base64,PHN2Zy8+")).with(staffKr()), 400);
        json(postJson("/approvals/signatures", Map.of("imageBase64", blank)).with(staffKr()), 400);
        json(postJson("/approvals/signatures", Map.of()).with(staffKr()), 400);

        JsonNode saved = json(postJson("/approvals/signatures", Map.of("imageBase64", good)).with(staffKr()), 200);
        assertThat(saved.get("sha256Checksum").asText()).hasSize(64);

        JsonNode mine = json(get("/bff/v1/approvals/signatures/me").with(staffKr()), 200);
        assertThat(mine.get("image_base64").asText()).isEqualTo(good);
        assertThat(mine.get("mime_type").asText()).isEqualTo("image/png");
        // 다른 사용자는 staff.kr 서명을 볼 수 없다 (본인 서명만 조회)
        assertThat(json(get("/bff/v1/approvals/signatures/me").with(ceoKr()), 200).toString()).doesNotContain(good);
    }

    // ---------------------------------------------------------------- DB 계층 RLS (앱 계정 직접 접속)

    @Test @Order(30)
    void 세션변수가_없으면_어떤_행도_보이지_않는다() throws Exception {
        try (Connection c = appConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM approval_documents")) {
            rs.next();
            assertThat(rs.getInt(1)).isZero();
        }
    }

    @Test @Order(31)
    void 다른법인_행_쓰기와_감사로그_삭제는_DB가_거부한다() throws Exception {
        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SELECT set_config('app.current_company_code', 'KR', true)");
                assertThatThrownBy(() -> st.executeUpdate(
                    "INSERT INTO central_audit_logs (trace_id, actor_user_id, company_code, service_name, resource_type, resource_id, action_code, decision, detail_json) " +
                    "VALUES ('t', 'x', 'VN', 's', 'r', '1', 'a', 'ALLOW', '{}'::jsonb)"))
                    .isInstanceOf(SQLException.class);
            }
            c.rollback();
            try (Statement st = c.createStatement()) {
                st.execute("SELECT set_config('app.current_company_code', 'KR', true)");
                assertThatThrownBy(() -> st.executeUpdate("DELETE FROM central_audit_logs")).isInstanceOf(SQLException.class);
            }
            c.rollback();
        }
    }

    // ---------------------------------------------------------------- 전자결재 S01 (이력·회수·재기안·대결·부서참조·공문·역할매핑·워터마크)

    private String docPath(long docId, String action) {
        return "/approvals/documents/" + docId + "/" + action;
    }

    @Test @Order(56)
    void 결재_이력은_참여자만_보고_회수와_재기안은_기안자만_상태규칙대로() throws Exception {
        long docId = leaveDraft("s01-withdraw", "INTERNAL");
        submitDraft(docId, "s01-withdraw", "INTERNAL");

        assertThat(json(get("/bff/v1" + docPath(docId, "history")).with(internal(staffKr())), 200).isArray()).isTrue();
        mvc.perform(get("/bff/v1" + docPath(docId, "history")).with(internal(ceoKr()))).andExpect(status().isForbidden());

        // 회수: 기안자 아니면 404, 1단계 미처리면 DRAFT 로
        json(postJson(docPath(docId, "withdraw"), Map.of()).with(internal(adminKr())), 404);
        assertThat(json(postJson(docPath(docId, "withdraw"), Map.of()).with(staffKr()), 200).get("status").asText()).isEqualTo("DRAFT");
        assertThat(contains(box("TEMP", staffKr()), docId)).isTrue();
        assertThat(contains(box("TODO", adminKr()), docId)).isFalse();

        // 재상신 → 진행 중에는 재기안 409, 완료 뒤 회수 409
        submitDraft(docId, "s01-withdraw", "INTERNAL");
        json(postJson(docPath(docId, "redraft"), Map.of()).with(staffKr()), 409);
        decide(docId, "APPROVE", adminKr(), 200);
        json(postJson(docPath(docId, "withdraw"), Map.of()).with(staffKr()), 409);

        // 재기안: 기안자만, 새 임시 저장 문서가 원문서를 가리킨다
        json(postJson(docPath(docId, "redraft"), Map.of()).with(internal(adminKr())), 404);
        JsonNode re = json(postJson(docPath(docId, "redraft"), Map.of()).with(staffKr()), 200);
        long newId = re.get("docId").asLong();
        assertThat(newId).isNotEqualTo(docId);
        assertThat(findDoc(box("TEMP", staffKr()), newId).get("origin_doc_id").asLong()).isEqualTo(docId);
        assertThat(json(get("/bff/v1" + docPath(docId, "history")).with(internal(staffKr())), 200).toString())
            .contains("WITHDRAW").contains("REDRAFT");
    }

    @Test @Order(57)
    void 대결_설정은_서버가_위임자를_정하고_대결자가_대신_결재한다() throws Exception {
        String to = java.time.OffsetDateTime.now().plusDays(1).toString();
        json(postJson("/approvals/agencies", Map.of("agencyUserId", "admin.kr", "validTo", to)).with(adminKr()), 400);
        json(postJson("/approvals/agencies", Map.of("agencyUserId", "staff.vn", "validTo", to)).with(adminKr()), 422);
        json(postJson("/approvals/agencies", Map.of("agencyUserId", "ceo.kr",
            "validTo", java.time.OffsetDateTime.now().plusDays(91).toString())).with(adminKr()), 400);

        long docId = leaveDraft("s01-agency", "INTERNAL");
        submitDraft(docId, "s01-agency", "INTERNAL");
        // 대결 설정 전에는 ceo.kr 이 처리할 수 없다
        decide(docId, "DELEGATE", ceoKr(), 403);

        // 본문에 granterUserId 를 넣어도 위임자는 로그인 사용자(admin.kr)
        long agencyId = json(postJson("/approvals/agencies", Map.of("agencyUserId", "ceo.kr", "granterUserId", "staff.kr",
            "validTo", to)).with(adminKr()), 200).get("agencyId").asLong();
        assertThat(dbString("SELECT granter_user_id FROM approval_agencies WHERE agency_id = " + agencyId)).isEqualTo("admin.kr");
        assertThat(json(get("/bff/v1/approvals/agencies").with(ceoKr()), 200).toString()).contains("\"agency_id\":" + agencyId);

        assertThat(decide(docId, "DELEGATE", ceoKr(), 200).get("status").asText()).isEqualTo("APPROVED");

        json(deleteReq("/approvals/agencies/" + agencyId).with(ceoKr()), 404);
        json(deleteReq("/approvals/agencies/" + agencyId).with(adminKr()), 200);
    }

    @Test @Order(58)
    void 부서_참조는_해당_부서원만_참조함과_PDF로_본다() throws Exception {
        long hrRef = leaveDraft("s01-dept-ref", "INTERNAL");
        // 다른 법인 부서는 지정할 수 없다
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        json(putJson("/approvals/documents/" + hrRef, Map.of("formId", leaveId, "title", "s01-dept-ref", "content", "x",
            "securityLevel", "INTERNAL", "deptReferenceIds", List.of("DEPT-VN-OPS"))).with(staffKr()), 422);
        submitDraft(hrRef, "s01-dept-ref", "INTERNAL", "deptReferenceIds", List.of("DEPT-KR-HR"));

        // ceo.kr(인사부) 는 상신 직후부터 참조함·PDF 허용
        assertThat(contains(box("REFERENCE", ceoKr()), hrRef)).isTrue();
        mvc.perform(get("/bff/v1/approvals/documents/" + hrRef + "/pdf").with(internal(ceoKr()))).andExpect(status().isOk());

        // IT 부서 참조 문서는 ceo.kr 에게 보이지 않는다
        long itRef = leaveDraft("s01-dept-ref-it", "INTERNAL");
        submitDraft(itRef, "s01-dept-ref-it", "INTERNAL", "deptReferenceIds", List.of("DEPT-KR-IT"));
        assertThat(contains(box("REFERENCE", ceoKr()), itRef)).isFalse();
        mvc.perform(get("/bff/v1/approvals/documents/" + itRef + "/pdf").with(internal(ceoKr()))).andExpect(status().isForbidden());
    }

    @Test @Order(59)
    void 공문은_결재_완료_뒤_수신부서에서만_접수하고_담당자가_처리한다() throws Exception {
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        // 수신 부서 없는 공문 상신, 알 수 없는 문서 종류는 400
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "s01-out-none", "docKind", "OUTBOUND")).with(staffKr()), 400);
        json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "s01-out-bad", "docKind", "MEMO")).with(staffKr()), 400);

        long docId = json(postJson("/approvals/documents", Map.of("formId", leaveId, "title", "s01-out", "docKind", "OUTBOUND",
            "receiverDeptIds", List.of("DEPT-KR-HR"))).with(staffKr()), 200).get("docId").asLong();
        assertThat(contains(box("RECEIVED", ceoKr()), docId)).isFalse();

        decide(docId, "APPROVE", adminKr(), 200);
        JsonNode receipt = findDoc(box("RECEIVED", ceoKr()), docId).get("receipts").get(0);
        assertThat(receipt.get("status").asText()).isEqualTo("RECEIVED");
        long receiptId = receipt.get("receipt_id").asLong();

        // 수신 부서가 아니면 404, 수신 부서원이 아닌 담당자는 422, 미지정 처리 완료는 409
        json(postJson("/approvals/receipts/" + receiptId + "/assign", Map.of("assigneeUserId", "staff.kr")).with(staffKr()), 404);
        json(postJson("/approvals/receipts/" + receiptId + "/assign", Map.of("assigneeUserId", "staff.vn")).with(staffVn()), 404);
        json(postJson("/approvals/receipts/" + receiptId + "/assign", Map.of("assigneeUserId", "staff.kr")).with(ceoKr()), 422);
        json(postJson("/approvals/receipts/" + receiptId + "/complete", Map.of()).with(ceoKr()), 409);

        json(postJson("/approvals/receipts/" + receiptId + "/assign", Map.of("assigneeUserId", "ceo.kr")).with(ceoKr()), 200);
        assertThat(json(postJson("/approvals/receipts/" + receiptId + "/complete", Map.of()).with(ceoKr()), 200)
            .get("status").asText()).isEqualTo("DONE");

        // DB 계층: 다른 법인 세션에서는 수신 행이 보이지 않는다
        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SELECT set_config('app.current_company_code', 'VN', true)");
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM approval_receipts WHERE receipt_id = " + receiptId)) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();
                }
            }
            c.rollback();
        }
    }

    @Test @Order(60)
    void 결재_역할_부서_매핑은_법인_관리자만_같은_법인_부서로() throws Exception {
        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "LEGAL_TEAM", "deptId", "DEPT-KR-HR")).with(staffKr()), 403);
        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "LEGAL_TEAM", "deptId", "DEPT-VN-OPS")).with(adminKr()), 422);
        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "DEPT_HEAD", "deptId", "DEPT-KR-HR")).with(adminKr()), 400);
        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "legal-team!", "deptId", "DEPT-KR-HR")).with(adminKr()), 400);

        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "LEGAL_TEAM", "deptId", "DEPT-KR-HR")).with(adminKr()), 200);
        assertThat(json(get("/bff/v1/admin/approval-role-depts").with(adminKr()), 200).toString()).contains("LEGAL_TEAM").contains("DEPT-KR-HR");
        json(putJson("/admin/approval-role-depts", Map.of("roleCode", "LEGAL_TEAM", "deptId", "")).with(adminKr()), 200);
        assertThat(json(get("/bff/v1/admin/approval-role-depts").with(adminKr()), 200).toString()).doesNotContain("LEGAL_TEAM");
    }

    @Test @Order(61)
    void 결재_PDF에는_내려받은_사용자_워터마크가_찍힌다() throws Exception {
        long docId = leaveDraft("s01-watermark", "INTERNAL");
        submitDraft(docId, "s01-watermark", "INTERNAL");
        byte[] pdf = mvc.perform(get("/bff/v1/approvals/documents/" + docId + "/pdf").with(internal(staffKr())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        try {
            String page = new String(reader.getPageContent(1), java.nio.charset.StandardCharsets.ISO_8859_1);
            assertThat(page).contains("USER staff.kr / KR /").contains("INTERNAL");
        } finally {
            reader.close();
        }
    }

    // ---------------------------------------------------------------- S02 양식 버전·조회 항목

    @Test @Order(62)
    void 양식_버전은_다른_법인에서_못_보고_ALL_양식_버전은_SYSTEM_ADMIN만_쓰며_게시본은_DB가_잠근다() throws Exception {
        long capexId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "CAPEX_APPROVAL"); // KR 양식
        long leaveReqId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ"); // ALL 양식
        RequestPostProcessor hrKr = user("staff.kr", "EMPLOYEE", "HR_ADMIN_KR");
        RequestPostProcessor hrVn = user("staff.vn", "EMPLOYEE", "HR_ADMIN_VN");

        // 마이그레이션: 기존 양식은 version 1 게시본을 가진다
        assertThat(json(get("/bff/v1/admin/approval-forms/" + capexId + "/versions").with(hrKr), 200).get(0).get("version_no").asInt()).isEqualTo(1);
        // 다른 법인 관리자는 존재도 알 수 없다
        json(get("/bff/v1/admin/approval-forms/" + capexId + "/versions").with(hrVn), 404);
        json(postJson("/admin/approval-forms/" + capexId + "/versions", Map.of()).with(hrVn), 404);
        // 전사(ALL) 양식 버전 쓰기는 SYSTEM_ADMIN 만
        json(postJson("/admin/approval-forms/" + leaveReqId + "/versions", Map.of()).with(hrKr), 403);
        long draftVersion = json(postJson("/admin/approval-forms/" + leaveReqId + "/versions", Map.of()).with(adminKr()), 200).get("versionId").asLong();
        json(postJson("/admin/approval-forms/" + leaveReqId + "/versions/" + draftVersion + "/publish", Map.of()).with(hrKr), 403);

        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                // VN 세션에서는 KR 버전이 안 보여 바뀌지 않는다
                st.execute("SELECT set_config('app.current_company_code', 'VN', true)");
                assertThat(st.executeUpdate("UPDATE approval_form_versions SET status = 'RETIRED' WHERE form_id = " + capexId)).isZero();
            }
            c.rollback();
            try (Statement st = c.createStatement()) {
                // 전역 쓰기 표시 없이 ALL 양식 버전을 만들 수 없다 (RLS WITH CHECK)
                st.execute("SELECT set_config('app.current_company_code', 'KR', true)");
                assertThatThrownBy(() -> st.executeUpdate("INSERT INTO approval_form_versions (form_id, version_no, schema_json, created_by) " +
                    "VALUES (" + leaveReqId + ", 99, '{}'::jsonb, 'x')")).isInstanceOf(SQLException.class);
            }
            c.rollback();
            try (Statement st = c.createStatement()) {
                // 게시된 버전의 정의는 바꿀 수 없다 (트리거)
                st.execute("SELECT set_config('app.current_company_code', 'KR', true)");
                assertThatThrownBy(() -> st.executeUpdate("UPDATE approval_form_versions SET schema_json = '{\"fields\":[]}'::jsonb " +
                    "WHERE form_id = " + capexId + " AND status = 'PUBLISHED'")).isInstanceOf(SQLException.class);
            }
            c.rollback();
            try (Statement st = c.createStatement()) {
                // 버전 행은 지울 수 없다 (권한 없음)
                st.execute("SELECT set_config('app.current_company_code', 'KR', true)");
                assertThatThrownBy(() -> st.executeUpdate("DELETE FROM approval_form_versions WHERE form_id = " + capexId)).isInstanceOf(SQLException.class);
            }
            c.rollback();
        }
    }

    /** 조회·사람·첨부 항목이 있는 KR 양식 (관리자 생성) */
    private long s02RefForm() throws Exception {
        JsonNode forms = json(get("/bff/v1/approvals/forms").with(staffKr()), 200);
        for (JsonNode f : forms) if ("KR_S02_REFS".equals(f.get("form_code").asText())) return f.get("form_id").asLong();
        return json(postJson("/admin/approval-forms", Map.of("formCode", "KR_S02_REFS", "formName", "S02 조회 양식", "schema", Map.of("fields", List.of(
            Map.of("key", "related", "label", "관련 문서", "type", "app_lookup", "lookup", Map.of("source", "approval_document")),
            Map.of("key", "owner", "label", "담당자", "type", "user"),
            Map.of("key", "evidence", "label", "증빙", "type", "file", "file", Map.of("maxFiles", 1)))))).with(adminKr()), 200).get("formId").asLong();
    }

    private int saveRefs(Long draftId, Map<String, Object> fields) throws Exception {
        Map<String, Object> body = Map.of("formId", s02RefForm(), "title", "s02-refs", "saveAsDraft", true, "fields", fields);
        MockHttpServletRequestBuilder req = draftId == null ? postJson("/approvals/documents", body) : putJson("/approvals/documents/" + draftId, body);
        return mvc.perform(req.with(staffKr())).andReturn().getResponse().getStatus();
    }

    @Test @Order(63)
    void 조회_항목은_볼_수_있는_같은_법인_대상만_주고_저장_값도_서버가_다시_확인한다() throws Exception {
        long mine = leaveDraft("s02-lookup-mine", "INTERNAL");
        submitDraft(mine, "s02-lookup-mine", "INTERNAL");
        long secret = leaveDraft("s02-lookup-secret", "CONFIDENTIAL");
        submitDraft(secret, "s02-lookup-secret", "CONFIDENTIAL");
        long ceoLeave = formId(json(get("/bff/v1/approvals/forms").with(ceoKr()), 200), "LEAVE_REQ");
        long ceoDoc = json(postJson("/approvals/documents", Map.of("formId", ceoLeave, "title", "s02-lookup-ceo",
            "line", List.of(Map.of("type", "APPROVAL", "userId", "admin.kr")))).with(ceoKr()), 200).get("docId").asLong();

        String found = json(get("/bff/v1/approvals/lookup").param("source", "approval_document").param("q", "s02-lookup").with(staffKr()), 200).toString();
        assertThat(found).contains("\"" + mine + "\"").doesNotContain("\"" + ceoDoc + "\"").doesNotContain("\"" + secret + "\"");
        // 다른 법인 사용자에게는 KR 문서·직원이 나오지 않는다
        assertThat(json(get("/bff/v1/approvals/lookup").param("source", "approval_document").param("q", "s02").with(staffVn()), 200)).isEmpty();
        assertThat(json(get("/bff/v1/approvals/lookup").param("source", "erp_user").param("q", "").with(staffVn()), 200).toString())
            .doesNotContain("staff.kr").doesNotContain("ceo.kr");
        json(get("/bff/v1/approvals/lookup").param("source", "works_item").with(staffKr()), 400);

        // 저장: 볼 수 없는 문서·다른 법인 직원은 거부, 표시 이름은 클라이언트 값이 아니라 DB 값
        assertThat(saveRefs(null, Map.of("related", Map.of("id", ceoDoc)))).isEqualTo(400);
        assertThat(saveRefs(null, Map.of("related", Map.of("id", secret)))).isEqualTo(400);
        assertThat(saveRefs(null, Map.of("owner", "staff.vn"))).isEqualTo(400);
        long draft = json(postJson("/approvals/documents", Map.of("formId", s02RefForm(), "title", "s02-refs", "saveAsDraft", true,
            "fields", Map.of("related", Map.of("id", mine, "display", "가짜"), "owner", Map.of("id", "ceo.kr", "display", "가짜")))).with(staffKr()), 200)
            .get("docId").asLong();
        String payload = findDoc(box("TEMP", staffKr()), draft).get("payload_json").asText();
        assertThat(payload).doesNotContain("가짜").contains("이대표").contains("s02-lookup-mine");
    }

    @Test @Order(64)
    void 첨부_항목은_그_문서의_첨부만_가리킬_수_있다() throws Exception {
        // 새 문서는 아직 첨부가 없다
        assertThat(saveRefs(null, Map.of("evidence", List.of(1)))).isEqualTo(400);
        long draftA = json(postJson("/approvals/documents", Map.of("formId", s02RefForm(), "title", "s02-file-a", "saveAsDraft", true)).with(staffKr()), 200)
            .get("docId").asLong();
        long draftB = json(postJson("/approvals/documents", Map.of("formId", s02RefForm(), "title", "s02-file-b", "saveAsDraft", true)).with(staffKr()), 200)
            .get("docId").asLong();
        long fileA = json(approvalUpload(draftA, "증빙.pdf", PDF_BYTES).with(staffKr()), 200).get("fileId").asLong();

        assertThat(saveRefs(draftB, Map.of("evidence", List.of(fileA)))).isEqualTo(400); // 다른 문서의 첨부
        assertThat(saveRefs(draftA, Map.of("evidence", List.of(fileA, fileA + 1000)))).isEqualTo(400); // 개수 초과
        assertThat(saveRefs(draftA, Map.of("evidence", List.of(fileA)))).isEqualTo(200);
    }

    @Test @Order(65)
    void 상신한_문서의_문서정보는_누구도_바꿀_수_없고_다른_사용자는_임시저장도_못_고친다() throws Exception {
        long docId = leaveDraft("s031-lock", "INTERNAL");
        long leaveId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ");
        Map<String, Object> change = new java.util.HashMap<>(Map.of("formId", leaveId, "title", "s031-lock", "content", "x",
            "saveAsDraft", true, "isPublic", false, "retentionYears", 1));

        // 남의 임시 저장(같은 법인 다른 사용자·다른 법인 사용자)은 404 — 존재도 드러내지 않는다
        json(putJson("/approvals/documents/" + docId, change).with(ceoKr()), 404);
        json(putJson("/approvals/documents/" + docId, change).with(staffVn()), 404);

        // 상신한 뒤에는 기안자도 공개여부·보존연한·결재선을 바꿀 수 없다 (409, DB 값 그대로)
        submitDraft(docId, "s031-lock", "INTERNAL", "isPublic", true, "retentionYears", 5);
        json(putJson("/approvals/documents/" + docId, change).with(staffKr()), 409);
        change.put("saveAsDraft", false);
        change.put("line", List.of(Map.of("type", "APPROVAL", "userId", "ceo.kr")));
        json(putJson("/approvals/documents/" + docId, change).with(staffKr()), 409);
        assertThat(dbString("SELECT is_public::text || '/' || retention_years FROM approval_documents WHERE doc_id = " + docId))
            .isEqualTo("true/5");

        // 결재 처리 요청에 문서정보를 끼워 보내도 무시된다 (처리 API 는 문서정보를 읽지 않는다)
        json(postJson("/approvals/documents/" + docId + "/decision",
            Map.of("decisionType", "APPROVE", "isPublic", false, "retentionYears", 1)).with(internal(adminKr())), 200);
        assertThat(dbString("SELECT is_public::text || '/' || retention_years FROM approval_documents WHERE doc_id = " + docId))
            .isEqualTo("true/5");
    }

    // ---------------------------------------------------------------- S04 양식 관리·구 양식 HTML 가져오기

    /** 직접 만든 샘플 양식 HTML (src/test/resources/form-import, 운영 양식 아님) */
    private static byte[] importFixture(String name) throws java.io.IOException {
        try (java.io.InputStream in = SecurityRegressionIT.class.getResourceAsStream("/form-import/" + name)) {
            return in.readAllBytes();
        }
    }

    private static MockMultipartFile htmlFile(String name, byte[] content) {
        return new MockMultipartFile("files", name, "text/html", content);
    }

    private MockHttpServletRequestBuilder importReq(String companyCode, MockMultipartFile... files) {
        org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder b = multipart("/bff/v1/admin/approval-forms/import");
        for (MockMultipartFile f : files) b.file(f);
        if (companyCode != null) b.param("companyCode", companyCode);
        return b.with(csrf());
    }

    private static int importedForms() throws SQLException {
        return Integer.parseInt(dbString("SELECT COUNT(*) FROM approval_form_templates WHERE form_code LIKE 'IMP\\_%'"));
    }

    private static List<Long> formIds(JsonNode forms) {
        List<Long> out = new java.util.ArrayList<>();
        for (JsonNode f : forms) out.add(f.get("form_id").asLong());
        return out;
    }

    @Test @Order(66)
    void 양식_HTML_가져오기는_법인_관리자만_검증된_HTML만_받고_HTML_없는_사용_중지_초안으로_만든다() throws Exception {
        RequestPostProcessor hrKr = user("staff.kr", "EMPLOYEE", "HR_ADMIN_KR");
        RequestPostProcessor hrVn = user("staff.vn", "EMPLOYEE", "HR_ADMIN_VN");
        byte[] leave = importFixture("leave_basic.html");
        int before = importedForms();
        String attachmentsBefore = dbString("SELECT COUNT(*) FROM approval_attachments");

        // 관리자가 아니면 403, 전사(ALL) 대상은 SYSTEM_ADMIN 만, 다른 법인은 고를 수 없다
        json(importReq(null, htmlFile("a.html", leave)).with(staffKr()), 403);
        json(importReq("ALL", htmlFile("a.html", leave)).with(hrKr), 403);
        json(importReq("VN", htmlFile("a.html", leave)).with(hrKr), 400);

        // 파일 검증: 확장자·바이너리·크기·개수. 하나라도 거부되면 아무것도 만들지 않는다
        json(importReq(null, htmlFile("a.html", leave), htmlFile("evil.exe", leave)).with(hrKr), 400);
        json(importReq(null, htmlFile("a.svg", leave)).with(hrKr), 400);
        json(importReq(null, htmlFile("a.html", "<html>\0</html>".getBytes(java.nio.charset.StandardCharsets.US_ASCII))).with(hrKr), 400);
        byte[] big = new byte[1024 * 1024 + 1];
        java.util.Arrays.fill(big, (byte) 'a');
        json(importReq(null, htmlFile("big.html", big)).with(hrKr), 413);
        MockMultipartFile[] many = new MockMultipartFile[21];
        for (int i = 0; i < many.length; i++) many[i] = htmlFile("f" + i + ".html", leave);
        json(importReq(null, many).with(hrKr), 400);
        json(importReq(null).with(hrKr), 400);
        assertThat(importedForms()).isEqualTo(before);

        // 정상: 파일마다 사용 중지 양식 + HTML_IMPORT DRAFT. 저장된 정의에 HTML·스크립트·외부 주소 없음
        JsonNode report = json(importReq(null, htmlFile("leave_basic.html", leave), htmlFile("grid.htm", importFixture("purchase_grid.html"))).with(hrKr), 200);
        assertThat(report).hasSize(2);
        JsonNode r0 = report.get(0);
        assertThat(r0.has("error")).isFalse();
        assertThat(r0.get("fieldCount").asInt()).isPositive();
        assertThat(r0.get("warnings").toString()).contains("결재란");
        long formId = r0.get("formId").asLong();
        long versionId = r0.get("versionId").asLong();
        assertThat(dbString("SELECT schema_json::text FROM approval_form_versions WHERE version_id = " + versionId))
            .doesNotContain("<").doesNotContain("alert").doesNotContain("cookie").doesNotContain("example.invalid");
        assertThat(dbString("SELECT status || '/' || origin || '/' || source_file_name FROM approval_form_versions WHERE version_id = " + versionId))
            .isEqualTo("DRAFT/HTML_IMPORT/leave_basic.html");
        assertThat(dbString("SELECT active_yn::text || '/' || company_code || '/' || COALESCE(current_version_id::text, 'none') " +
            "FROM approval_form_templates WHERE form_id = " + formId)).isEqualTo("false/KR/none");
        // 업로드 파일은 저장하지 않는다
        assertThat(dbString("SELECT COUNT(*) FROM approval_attachments")).isEqualTo(attachmentsBefore);

        // 게시 전에는 기안 목록에 없고, 기안·사용 전환도 안 된다
        assertThat(formIds(json(get("/bff/v1/approvals/forms").with(staffKr()), 200))).doesNotContain(formId);
        json(postJson("/approvals/documents", Map.of("formId", formId, "title", "imp", "saveAsDraft", true)).with(staffKr()), 400);
        json(putJson("/admin/approval-forms/" + formId, Map.of("active", true)).with(hrKr), 409);

        // 다른 법인 관리자는 존재도 모른다
        json(get("/bff/v1/admin/approval-forms/" + formId + "/versions").with(hrVn), 404);
        assertThat(formIds(json(get("/bff/v1/admin/approval-forms").with(hrVn), 200))).doesNotContain(formId);

        // SYSTEM_ADMIN 은 전사(ALL) 양식으로 가져올 수 있다
        JsonNode all = json(importReq("ALL", htmlFile("all.html", leave)).with(adminKr()), 200);
        assertThat(dbString("SELECT company_code FROM approval_form_templates WHERE form_id = " + all.get(0).get("formId").asLong())).isEqualTo("ALL");
    }

    @Test @Order(67)
    void 양식_관리_목록_복제_v2_변환은_관리_권한과_법인_범위를_지킨다() throws Exception {
        RequestPostProcessor hrKr = user("staff.kr", "EMPLOYEE", "HR_ADMIN_KR");
        RequestPostProcessor hrVn = user("staff.vn", "EMPLOYEE", "HR_ADMIN_VN");
        long capexId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "CAPEX_APPROVAL"); // KR 양식
        long leaveReqId = formId(json(get("/bff/v1/approvals/forms").with(staffKr()), 200), "LEAVE_REQ"); // ALL 양식

        // 목록: 관리자만, 현재 법인 + ALL, 사용 중지 양식 포함. 다른 법인 필터는 400
        json(get("/bff/v1/admin/approval-forms").with(staffKr()), 403);
        assertThat(formIds(json(get("/bff/v1/admin/approval-forms").with(hrKr), 200))).contains(capexId, leaveReqId);
        assertThat(json(get("/bff/v1/admin/approval-forms").param("status", "INACTIVE").with(hrKr), 200).toString()).contains("IMP_");
        assertThat(formIds(json(get("/bff/v1/admin/approval-forms").param("company", "ALL").with(hrKr), 200)))
            .contains(leaveReqId).doesNotContain(capexId);
        json(get("/bff/v1/admin/approval-forms").param("company", "VN").with(hrKr), 400);
        json(get("/bff/v1/admin/approval-forms").param("status", "X").with(hrKr), 400);
        assertThat(formIds(json(get("/bff/v1/admin/approval-forms").with(hrVn), 200))).doesNotContain(capexId);

        // 복제: 대상은 현재 법인(관리자) 또는 ALL(SYSTEM_ADMIN). 다른 법인 양식은 보이지 않는다
        JsonNode copy = json(postJson("/admin/approval-forms/" + leaveReqId + "/clone",
            Map.of("formCode", "KR_LEAVE_COPY", "formName", "휴가 복사본")).with(hrKr), 200);
        assertThat(copy.get("companyCode").asText()).isEqualTo("KR");
        assertThat(copy.get("active").asBoolean()).isFalse();
        json(postJson("/admin/approval-forms/" + leaveReqId + "/clone", Map.of("formCode", "KR_LEAVE_COPY", "formName", "x")).with(hrKr), 409);
        json(postJson("/admin/approval-forms/" + capexId + "/clone", Map.of("formCode", "ALL_CAPEX", "formName", "x", "targetCompany", "ALL")).with(hrKr), 403);
        json(postJson("/admin/approval-forms/" + capexId + "/clone", Map.of("formCode", "VN_CAPEX", "formName", "x", "targetCompany", "VN")).with(hrKr), 400);
        json(postJson("/admin/approval-forms/" + capexId + "/clone", Map.of("formCode", "VN_CAPEX", "formName", "x")).with(hrVn), 404);
        json(postJson("/admin/approval-forms/" + capexId + "/clone", Map.of("formCode", "bad code", "formName", "x")).with(hrKr), 400);

        // v2 변환: 관리자 아님 403, 전사 양식은 SYSTEM_ADMIN 만(건너뛰기 보고), 다른 법인 양식은 찾을 수 없음
        json(postJson("/admin/approval-forms/upgrade-v2", Map.of()).with(staffKr()), 403);
        assertThat(json(postJson("/admin/approval-forms/upgrade-v2", Map.of("formIds", List.of(leaveReqId))).with(hrKr), 200)
            .get(0).get("skipped").asText()).contains("권한");
        assertThat(json(postJson("/admin/approval-forms/upgrade-v2", Map.of("formIds", List.of(capexId))).with(hrVn), 200)
            .get(0).get("skipped").asText()).contains("찾을 수 없");
        json(postJson("/admin/approval-forms/upgrade-v2", Map.of("formIds", "x")).with(hrKr), 400);
        assertThat(dbString("SELECT COUNT(*) FROM approval_form_versions WHERE form_id IN (" + leaveReqId + ", " + capexId + ") AND origin = 'V1_UPGRADE'"))
            .isEqualTo("0");
    }

    // ---------------------------------------------------------------- 헬퍼

    private static Connection appConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "gw_app", APP_DB_PASSWORD);
    }

    /** 검증용 소유자 계정 (감사로그 확인 전용, 앱은 사용하지 않음) */
    private static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** 조건에 맞는 감사로그 결정값을 기록 순서대로 반환 (검증용 소유자 계정으로 조회) */
    private static List<String> auditDecisions(String where) throws SQLException {
        List<String> out = new java.util.ArrayList<>();
        try (Connection c = ownerConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT decision FROM central_audit_logs WHERE " + where + " ORDER BY audit_id")) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private static long formId(JsonNode forms, String code) {
        for (JsonNode f : forms) if (code.equals(f.get("form_code").asText())) return f.get("form_id").asLong();
        throw new AssertionError("양식 없음: " + code);
    }

    private static long boardId(JsonNode boards, String code) {
        for (JsonNode b : boards) if (code.equals(b.get("board_code").asText())) return b.get("board_id").asLong();
        throw new AssertionError("게시판 없음: " + code);
    }

    private static JsonNode findDoc(JsonNode docs, long docId) {
        for (JsonNode d : docs) if (d.get("doc_id").asLong() == docId) return d;
        throw new AssertionError("문서 없음: " + docId);
    }
}
