package com.groupware.runtime.approval.migration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.groupware.runtime.approval.ApprovalFormFields;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** S04 구 양식 HTML → v2 변환기. 픽스처는 직접 만든 샘플 HTML (운영 양식 아님) */
class LegacyHtmlFormConverterTest {

    private final ObjectMapper om = new ObjectMapper();

    private static String fixture(String name) throws Exception {
        try (InputStream in = LegacyHtmlFormConverterTest.class.getResourceAsStream("/form-import/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 변환 결과는 서버 정의 검증을 그대로 통과해야 한다 */
    private ObjectNode convertValid(String html, LegacyHtmlFormConverter.Result[] holder) {
        LegacyHtmlFormConverter.Result r = LegacyHtmlFormConverter.convert(html, "파일이름");
        if (holder != null) holder[0] = r;
        return ApprovalFormFields.validateDefinitions(r.schema());
    }

    private static JsonNode field(JsonNode schema, String key) {
        for (JsonNode f : schema.get("fields")) if (key.equals(f.get("key").asText())) return f;
        throw new AssertionError("항목 없음: " + key + " in " + schema);
    }

    private static JsonNode byLabel(JsonNode schema, String label) {
        for (JsonNode f : schema.get("fields")) if (label.equals(f.get("label").asText())) return f;
        throw new AssertionError("라벨 없음: " + label + " in " + schema);
    }

    @Test
    void 라벨_입력_표를_항목과_배치로_옮기고_결재란은_건너뛴다() throws Exception {
        LegacyHtmlFormConverter.Result[] r = new LegacyHtmlFormConverter.Result[1];
        ObjectNode s = convertValid(fixture("leave_basic.html"), r);

        assertThat(r[0].title()).isEqualTo("휴가 신청서 (샘플)");
        assertThat(s.get("schemaVersion").asInt()).isEqualTo(2);
        JsonNode applicant = field(s, "applicant");
        assertThat(applicant.get("label").asText()).isEqualTo("신청자"); // "* 신청자 :" → 표시 떼기
        assertThat(applicant.get("type").asText()).isEqualTo("text");
        assertThat(applicant.get("required").asBoolean()).isTrue();
        assertThat(applicant.get("placeholder").asText()).isEqualTo("이름");
        JsonNode leaveType = field(s, "leaveType");
        assertThat(leaveType.get("type").asText()).isEqualTo("select");
        assertThat(leaveType.get("options").toString()).isEqualTo("[\"연차\",\"반차\"]"); // 안내 줄("선택") 빼고 중복 제거
        assertThat(field(s, "startDate").get("type").asText()).isEqualTo("dateRange");
        assertThat(field(s, "startDate").get("label").asText()).isEqualTo("휴가 기간");
        assertThat(field(s, "reason").get("type").asText()).isEqualTo("textarea");
        assertThat(byLabel(s, "아래 항목을 모두 적어 주세요.").get("type").asText()).isEqualTo("label");
        // 숨김·버튼은 항목이 아니다
        assertThat(s.toString()).doesNotContain("docId").doesNotContain("저장");

        // 같은 줄의 신청자·휴가 종류는 한 배치 줄 (2열 구역, 제목 = caption)
        JsonNode table = null;
        for (JsonNode sec : s.at("/layout/sections")) if ("신청 내용".equals(sec.path("title").asText())) table = sec;
        assertThat(table).isNotNull();
        assertThat(table.get("columns").asInt()).isEqualTo(2);
        assertThat(table.at("/rows/0").toString()).contains("applicant").contains("leaveType");
        assertThat(table.at("/rows/1/0/span").asInt()).isEqualTo(2); // 기간 한 칸이 줄 전체

        // 결재란은 무시하고 경고
        assertThat(s.toString()).doesNotContain("담당").doesNotContain("팀장");
        assertThat(r[0].warnings()).anyMatch(w -> w.startsWith("결재란"));
        // 편집기 iframe → 안내 글 + 경고
        JsonNode editor = byLabel(s, "내용");
        assertThat(editor.get("type").asText()).isEqualTo("label");
        assertThat(r[0].warnings()).anyMatch(w -> w.contains("iframe"));
    }

    @Test
    void 스크립트_이벤트_외부_리소스와_HTML_태그는_결과에_남지_않는다() throws Exception {
        String json = om.writeValueAsString(convertValid(fixture("leave_basic.html"), null));
        assertThat(json).doesNotContain("<").doesNotContain(">")
            .doesNotContain("alert").doesNotContain("cookie").doesNotContain("onclick").doesNotContain("onfocus")
            .doesNotContain("example.invalid").doesNotContain("기본값");
    }

    @Test
    void 반복_행_표는_grid_로_옮기고_열_형식을_입력_요소에서_정한다() throws Exception {
        LegacyHtmlFormConverter.Result[] r = new LegacyHtmlFormConverter.Result[1];
        ObjectNode s = convertValid(fixture("purchase_grid.html"), r);

        JsonNode grid = byLabel(s, "품목 내역");
        assertThat(grid.get("type").asText()).isEqualTo("grid");
        assertThat(grid.get("rows").asInt()).isEqualTo(3);
        JsonNode cols = grid.get("columns");
        assertThat(cols).hasSize(4);
        assertThat(cols.get(0).get("label").asText()).isEqualTo("품목");
        assertThat(cols.get(0).get("type").asText()).isEqualTo("text");
        assertThat(cols.get(1).get("type").asText()).isEqualTo("number");
        assertThat(cols.get(2).get("type").asText()).isEqualTo("date");
        assertThat(cols.get(3).get("type").asText()).isEqualTo("select");
        assertThat(cols.get(3).get("options").toString()).isEqualTo("[\"소모품\",\"비품\"]");

        // 7열 표는 6열만, 데이터 1행은 자유 행(0)
        JsonNode wide = byLabel(s, "표 1");
        assertThat(wide.get("columns")).hasSize(6);
        assertThat(wide.get("rows").asInt()).isZero();
        assertThat(r[0].warnings()).anyMatch(w -> w.contains("6개"));

        // 표 밖 한 줄: 날짜 2개 + "~" → 기간, 라벨은 같은 줄 앞 글자
        JsonNode period = field(s, "reqFrom");
        assertThat(period.get("type").asText()).isEqualTo("dateRange");
        assertThat(period.get("label").asText()).isEqualTo("요청일");
    }

    @Test
    void 선택_상자_한글_name_라벨_없는_칸_안쪽_표_인식_불가_요소() throws Exception {
        LegacyHtmlFormConverter.Result[] r = new LegacyHtmlFormConverter.Result[1];
        ObjectNode s = convertValid(fixture("misc_controls.html"), r);
        List<String> w = r[0].warnings();

        assertThat(field(s, "tripType").get("options").toString()).isEqualTo("[\"국내\",\"해외\"]");
        JsonNode card = field(s, "useCard");
        assertThat(card.get("options").toString()).isEqualTo("[\"예\",\"아니오\"]");
        assertThat(w).anyMatch(x -> x.startsWith("단독 체크 상자"));
        // 한글 name 은 key 규칙에 안 맞아 fN
        assertThat(byLabel(s, "목적지").get("key").asText()).matches("f\\d+");
        // 라벨 없는 칸 → "항목 N" + 경고
        assertThat(field(s, "noLabel").get("label").asText()).startsWith("항목 ");
        assertThat(w).anyMatch(x -> x.startsWith("라벨을 찾지 못한"));
        // 안쪽 표의 항목도 옮긴다
        assertThat(field(s, "departAt").get("label").asText()).isEqualTo("출발 시각");
        // 지원 안 하는 type → 글 입력 + 경고
        assertThat(field(s, "color").get("type").asText()).isEqualTo("text");
        assertThat(w).anyMatch(x -> x.contains("type=color"));
        // contenteditable 편집 영역 → 안내 글 + 경고
        assertThat(w).anyMatch(x -> x.contains("인식할 수 없는 요소(div)"));
    }

    @Test
    void 항목_200개_한도와_구역_30개_한도를_넘어도_검증을_통과한다() {
        StringBuilder many = new StringBuilder("<table>");
        for (int i = 0; i < 250; i++) many.append("<tr><td>칸").append(i).append("</td><td><input name=\"k").append(i).append("\"></td></tr>");
        many.append("</table>");
        LegacyHtmlFormConverter.Result[] r = new LegacyHtmlFormConverter.Result[1];
        ObjectNode s = convertValid(many.toString(), r);
        assertThat(s.get("fields")).hasSize(LegacyHtmlFormConverter.MAX_FIELDS);
        assertThat(r[0].warnings()).anyMatch(x -> x.contains("200개를 넘어"));

        StringBuilder tables = new StringBuilder();
        for (int i = 0; i < 40; i++) tables.append("<p>안내").append(i).append("</p><table><tr><td>칸").append(i).append("</td><td><input></td></tr></table>");
        ObjectNode s2 = convertValid(tables.toString(), r);
        assertThat(s2.at("/layout/sections").size()).isLessThanOrEqualTo(30);
        assertThat(s2.get("fields")).hasSize(80);
    }

    @Test
    void 입력_항목이_없으면_경고하고_제목은_파일_이름을_쓴다() {
        LegacyHtmlFormConverter.Result[] r = new LegacyHtmlFormConverter.Result[1];
        ObjectNode s = convertValid("", r);
        assertThat(r[0].title()).isEqualTo("파일이름");
        assertThat(s.get("fields")).isEmpty();
        assertThat(r[0].warnings()).anyMatch(x -> x.startsWith("인식한 입력 항목이 없습니다"));
    }

    @Test
    void v1_양식은_항목_그대로_1열_배치로_바꾸고_본문_입력_양식과_v2는_건너뛴다() throws Exception {
        JsonNode v1 = om.readTree("""
            {"retentionYears":5,"fields":[
              {"key":"kind","label":"종류","type":"select","options":["가","나"]},
              {"key":"items","label":"품목","type":"grid","columns":["이름","수량"],"rows":["1","2"]}]}""");
        LegacySchemaUpgrader.Result r = LegacySchemaUpgrader.upgrade(v1);
        ObjectNode v2 = ApprovalFormFields.validateDefinitions(r.schema());
        assertThat(v2.get("schemaVersion").asInt()).isEqualTo(2);
        assertThat(v2.get("fields")).isEqualTo(ApprovalFormFields.validateDefinitions(v1).get("fields"));
        assertThat(v2.at("/layout/sections/0/columns").asInt()).isEqualTo(1);
        assertThat(v2.at("/layout/sections/0/rows")).hasSize(2);
        assertThat(v2.get("retentionYears").asInt()).isEqualTo(5);

        assertThat(LegacySchemaUpgrader.upgrade(om.readTree("{\"fields\":[\"title\",\"content\"]}")).skipReason()).contains("본문 입력");
        assertThat(LegacySchemaUpgrader.upgrade(om.readTree("{\"fields\":[]}")).skipReason()).contains("본문 입력");
        assertThat(LegacySchemaUpgrader.upgrade(v2).skipReason()).contains("이미 v2");

        // 100개 넘는 항목은 구역을 나눈다 (구역당 100줄 한도)
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 150; i++) many.add("{\"key\":\"k" + i + "\",\"label\":\"칸" + i + "\",\"type\":\"text\"}");
        ObjectNode big = ApprovalFormFields.validateDefinitions(
            LegacySchemaUpgrader.upgrade(om.readTree("{\"fields\":[" + String.join(",", many) + "]}")).schema());
        assertThat(big.at("/layout/sections")).hasSize(2);
    }
}
