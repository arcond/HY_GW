package com.groupware.runtime.approval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S02 양식 엔진: v2 정의 검증(FormSchemaValidator 역할), 새 필드 형식, 단계 권한 판정, 기존 양식 호환 */
class ApprovalFormSchemaTest {

    private final ObjectMapper om = new ObjectMapper();

    /** 계약 docs/contracts/field_schema.json 의 예시와 같은 모양 */
    private static final String V2 = """
        {"schemaVersion":2,"retentionYears":5,
         "fields":[
           {"key":"leaveType","label":"휴가 종류","type":"select","required":true,"options":["연차","반차"]},
           {"key":"period","label":"기간","type":"dateRange","required":true,"countDays":true},
           {"key":"relatedDoc","label":"관련 문서","type":"app_lookup","lookup":{"source":"approval_document","filter":{"status":"APPROVED"},"displayFields":["docNo","title"]}},
           {"key":"gaMemo","label":"총무팀 확인","type":"textarea"}],
         "layout":{"sections":[{"title":"신청 내용","columns":2,"rows":[[{"field":"leaveType"},{"field":"period"}],[{"field":"relatedDoc","span":2}],[{"field":"gaMemo","span":2}]]}]},
         "permissions":[
           {"stage":"DRAFT","fields":["gaMemo"],"access":"hidden"},
           {"stage":"AGREEMENT","role":"GA_TEAM","fields":["gaMemo"],"access":"editable"}]}""";

    private ObjectNode v2() throws Exception {
        return (ObjectNode) om.readTree(V2);
    }

    private void rejects(JsonNode schema, String message) {
        assertThatThrownBy(() -> ApprovalFormFields.validateDefinitions(schema))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining(message);
    }

    @Test
    void 계약_예시_v2_정의는_통과하고_배치와_권한을_보존한다() throws Exception {
        ObjectNode out = ApprovalFormFields.validateDefinitions(v2());
        assertThat(out.get("schemaVersion").asInt()).isEqualTo(2);
        assertThat(out.at("/layout/paper").asText()).isEqualTo("A4");
        assertThat(out.at("/layout/sections/0/rows/1/0/span").asInt()).isEqualTo(2);
        assertThat(out.get("permissions")).hasSize(2);
        assertThat(out.at("/fields/2/lookup/filter/status").asText()).isEqualTo("APPROVED");
    }

    @Test
    void 기존_시드_양식_정의는_모두_그대로_통과한다() throws Exception {
        // infra/db/13·15 의 $json$ 정의 (휴가신청서·명함·연구소 ISO·문서등록·비자발급) + 자유 양식(일반 기안·설비투자)
        List<String> seeds = new ArrayList<>(List.of("{\"fields\":[\"title\",\"content\"]}"));
        Pattern json = Pattern.compile("\\$json\\$(.*?)\\$json\\$", Pattern.DOTALL);
        for (String f : List.of("13_approval_form_catalog.sql", "15_approval_form_designer.sql")) {
            Matcher m = json.matcher(Files.readString(Path.of("../../infra/db", f)));
            while (m.find()) seeds.add(m.group(1));
        }
        assertThat(seeds).hasSizeGreaterThanOrEqualTo(6);
        for (String seed : seeds) {
            JsonNode schema = om.readTree(seed);
            if (schema.path("fields").path(0).isTextual()) continue; // 자유 양식은 관리자 화면에서 정의를 저장하지 않는다
            ObjectNode out = ApprovalFormFields.validateDefinitions(schema);
            assertThat(out.has("schemaVersion")).as("v1 출력 모양 유지").isFalse();
            assertThat(out.get("fields")).hasSize(schema.get("fields").size());
        }
    }

    @Test
    void 잘못된_v2_정의는_거부한다() throws Exception {
        ObjectNode dup = v2();
        ((ObjectNode) dup.at("/fields/3")).put("key", "leaveType");
        rejects(dup, "중복");

        ObjectNode missingRef = v2();
        ((ObjectNode) missingRef.at("/layout/sections/0/rows/2/0")).put("field", "nope");
        rejects(missingRef, "배치가 없는 항목");

        ObjectNode notPlaced = v2();
        ((com.fasterxml.jackson.databind.node.ArrayNode) notPlaced.at("/layout/sections/0/rows")).remove(2);
        rejects(notPlaced, "놓이지 않은 항목");

        ObjectNode badPerm = v2();
        ((ObjectNode) badPerm.at("/permissions/0")).putArray("fields").add("ghost");
        rejects(badPerm, "단계 권한이 없는 항목");

        ObjectNode badStage = v2();
        ((ObjectNode) badStage.at("/permissions/0")).put("stage", "ADMIN");
        rejects(badStage, "단계가 올바르지 않습니다");

        ObjectNode badSource = v2();
        ((ObjectNode) badSource.at("/fields/2/lookup")).put("source", "works_item");
        rejects(badSource, "지원하지 않는 조회 대상");

        ObjectNode badFilter = v2();
        ((ObjectNode) badFilter.at("/fields/2/lookup")).putObject("filter").put("sql", "1=1");
        rejects(badFilter, "허용되지 않는 조회 조건");

        ObjectNode tooManyFiles = v2();
        ((ObjectNode) tooManyFiles.at("/fields/3")).put("type", "file").putObject("file").put("maxFiles", 11);
        rejects(tooManyFiles, "첨부 개수");

        ObjectNode v1WithLayout = v2();
        v1WithLayout.remove("schemaVersion");
        rejects(v1WithLayout, "schemaVersion 2");
    }

    @Test
    void 새_필드_형식의_값을_검증한다() throws Exception {
        JsonNode schema = ApprovalFormFields.validateDefinitions(om.readTree("""
            {"fields":[
              {"key":"amount","label":"금액","type":"number","min":0,"max":1000000},
              {"key":"due","label":"납기","type":"date"},
              {"key":"owner","label":"담당자","type":"user"},
              {"key":"files","label":"증빙","type":"file","file":{"maxFiles":2}},
              {"key":"guide","label":"안내","type":"label"},
              {"key":"items","label":"품목","type":"grid","rows":0,"columns":[{"key":"qty","label":"수량","type":"number"},{"key":"name","label":"품명"}]}]}"""));
        List<JsonNode> defs = ApprovalFormFields.definitions(om, schema.toString());

        Map<String, Object> v = ApprovalFormFields.validate(defs, Map.of(
            "amount", "1,500", "due", "2026-12-31", "owner", Map.of("id", "staff.kr", "display", "가짜 이름"),
            "files", List.of(3, 3, 4), "items", Map.of("0", Map.of("0", "2", "1", "볼트"))), true);
        assertThat(v.get("amount")).hasToString("1500");
        assertThat(v.get("due")).isEqualTo("2026-12-31");
        assertThat(v.get("owner")).isEqualTo(Map.of("id", "staff.kr")); // 표시 이름은 서버가 DB로 채운다
        assertThat(v.get("files")).isEqualTo(List.of(3L, 4L));
        assertThat(((Map<?, ?>) ((Map<?, ?>) v.get("items")).get("0")).get("0")).hasToString("2");

        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("amount", -1), false)).hasMessageContaining("이상");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("amount", "abc"), false)).hasMessageContaining("숫자");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("files", List.of(1, 2, 3)), false)).hasMessageContaining("최대 2개");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("guide", "x"), false)).hasMessageContaining("입력할 수 없는");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("owner", "x' OR 1=1"), false)).hasMessageContaining("선택 값");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("items", Map.of("0", Map.of("0", "two"))), false)).hasMessageContaining("숫자");
    }

    @Test
    void 단계_권한은_기본값_역할_우선_가장_좁은_권한으로_판정한다() throws Exception {
        JsonNode perms = v2().get("permissions");
        Function<String, String> holder = role -> "GA_TEAM".equals(role) ? "kr.g1" : null;
        ApprovalFormAccess.Stage draft = ApprovalFormAccess.Stage.draft("staff.kr");
        ApprovalFormAccess.Stage approval = ApprovalFormAccess.Stage.ofStep("APPROVAL", 1, "admin.kr");
        ApprovalFormAccess.Stage gaAgreement = ApprovalFormAccess.Stage.ofStep("AGREEMENT", 2, "kr.g1");
        ApprovalFormAccess.Stage otherAgreement = ApprovalFormAccess.Stage.ofStep("AGREEMENT", 2, "kr.a1");

        // 규칙 없음: 기안은 editable, 그 외 readonly
        assertThat(ApprovalFormAccess.access(perms, "leaveType", draft, holder)).isEqualTo("editable");
        assertThat(ApprovalFormAccess.access(perms, "leaveType", approval, holder)).isEqualTo("readonly");
        // 기안 단계 숨김, 총무팀 역할 합의자만 editable (같은 합의 단계라도 역할이 아니면 기본 readonly)
        assertThat(ApprovalFormAccess.access(perms, "gaMemo", draft, holder)).isEqualTo("hidden");
        assertThat(ApprovalFormAccess.access(perms, "gaMemo", gaAgreement, holder)).isEqualTo("editable");
        assertThat(ApprovalFormAccess.access(perms, "gaMemo", otherAgreement, holder)).isEqualTo("readonly");
        // 역할을 풀 수 없으면(매핑 없음) 역할 규칙은 맞지 않는다
        assertThat(ApprovalFormAccess.access(perms, "gaMemo", gaAgreement, role -> null)).isEqualTo("readonly");
        // 여러 단계를 맡으면 보기 권한은 가장 넓은 것, 맡은 단계가 없으면 열람자
        assertThat(ApprovalFormAccess.viewAccess(perms, "gaMemo", List.of(draft, approval), holder)).isEqualTo("readonly");
        assertThat(ApprovalFormAccess.viewAccess(perms, "gaMemo", List.of(), holder)).isEqualTo("readonly");
        assertThat(ApprovalFormAccess.hiddenSomewhere(perms, "gaMemo")).isTrue();
        assertThat(ApprovalFormAccess.hiddenSomewhere(perms, "leaveType")).isFalse();

        // 같은 단계에 일반 규칙이 둘이면 더 좁은 쪽
        JsonNode both = om.readTree("""
            [{"stage":"STEP:1","fields":["x"],"access":"editable"},{"stage":"APPROVAL","fields":["x"],"access":"hidden"}]""");
        assertThat(ApprovalFormAccess.access(both, "x", approval, holder)).isEqualTo("hidden");
    }

    @Test
    void v2_스냅샷은_배치와_권한만_추가하고_v1은_비어_있다() throws Exception {
        String v2 = ApprovalFormFields.validateDefinitions(v2()).toString();
        Map<String, Object> extras = ApprovalFormFields.snapshotExtras(om, v2);
        assertThat(extras).containsKeys("formSchemaVersion", "formLayout", "formPermissions");
        assertThat(ApprovalFormFields.snapshotExtras(om, "{\"fields\":[\"title\",\"content\"]}")).isEmpty();
    }
}
