package com.groupware.runtime.approval;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 휴가신청서 구조화 입력: 검증·사용일수·요약 (infra/db/13 의 정의와 같은 모양) */
class ApprovalFormFieldsTest {

    private static final String LEAVE = """
        {"retentionYears":10,"fields":[
          {"key":"leaveType","label":"휴가 종류","type":"select","required":true,"options":["연차","오전 반차","오후 반차"]},
          {"key":"period","label":"휴가 기간","type":"dateRange","required":true,"countDays":true,
           "halfDayField":"leaveType","halfDayOptions":["오전 반차","오후 반차"]},
          {"key":"reason","label":"휴가 사유","type":"textarea","required":true}]}""";

    private final List<JsonNode> defs = ApprovalFormFields.definitions(new ObjectMapper(), LEAVE);

    @Test
    void countsWeekdaysAndHalfDays() {
        // 2026-12-04 금 ~ 12-08 화: 금·월·화 = 3일 (주말 제외)
        Map<String, Object> v = ApprovalFormFields.validate(defs, Map.of(
            "leaveType", "연차", "period", Map.of("from", "2026-12-04", "to", "2026-12-08", "days", 99), "reason", "가족 행사"), true);
        assertThat(v.get("period")).isEqualTo(Map.of("from", "2026-12-04", "to", "2026-12-08", "days", 3.0));
        assertThat(ApprovalFormFields.summary(defs, v))
            .isEqualTo("휴가 종류: 연차\n휴가 기간: 2026-12-04 ~ 2026-12-08 (3일)\n휴가 사유: 가족 행사");

        // 반차는 시작일 하루, 0.5일 (종료일은 무시)
        Map<String, Object> half = ApprovalFormFields.validate(defs, Map.of(
            "leaveType", "오전 반차", "period", Map.of("from", "2026-12-09", "to", "2026-12-20"), "reason", "병원"), true);
        assertThat(half.get("period")).isEqualTo(Map.of("from", "2026-12-09", "to", "2026-12-09", "days", 0.5));
        assertThat(ApprovalFormFields.businessDays(LocalDate.parse("2026-12-05"), LocalDate.parse("2026-12-06"), false)).isZero();
    }

    @Test
    void requiredOnlyOnSubmitAndRejectsBadInput() {
        assertThat(ApprovalFormFields.validate(defs, Map.of("reason", "초안"), false)).isEqualTo(Map.of("reason", "초안"));
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("reason", "초안"), true))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("휴가 종류");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("leaveType", "무급"), false))
            .hasMessageContaining("선택할 수 없는 값");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("hack", "x"), false))
            .hasMessageContaining("양식에 없는 항목");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("period", Map.of("from", "2026-12-10", "to", "2026-12-01")), false))
            .hasMessageContaining("종료일");
        assertThatThrownBy(() -> ApprovalFormFields.validate(defs, Map.of("period", Map.of("from", "12/10")), false))
            .hasMessageContaining("날짜 형식");
    }

    @Test
    void legacyFreeFormHasNoFields() {
        assertThat(ApprovalFormFields.definitions(new ObjectMapper(), "{\"fields\":[\"title\",\"content\"]}")).isEmpty();
        assertThat(ApprovalFormFields.validate(List.of(), null, true)).isEmpty();
    }

    // ---------------------------------------------------------------- 양식 디자이너: 정의 검증·새 유형·정리

    private static final ObjectMapper OM = new ObjectMapper();

    private static JsonNode json(String s) {
        try {
            return OM.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String DESIGNED = """
        {"retentionYears":5,"notes":["안내"],"fields":[
          {"key":"card","label":"명함","type":"grid","required":true,"rows":["이름","부서"],"columns":["한글","영문"]},
          {"key":"product","label":"제품","type":"cascade","inline":true,"levels":["분류1","분류2","분류3"],
           "tree":[{"label":"제어계측","children":[{"label":"온도조절계","children":[{"label":"TH500"}]}]}]},
          {"key":"body","label":"내용","type":"richtext","required":true}]}""";

    @Test
    void validateDefinitionsNormalizesAndRejects() {
        ObjectNode ok = ApprovalFormFields.validateDefinitions(json(DESIGNED));
        assertThat(ok.at("/fields/0/inline").asBoolean()).isFalse();
        assertThat(ok.at("/fields/1/inline").asBoolean()).isTrue();
        assertThat(ok.at("/fields/1/tree/0/children/0/children/0/label").asText()).isEqualTo("TH500");
        assertThat(ApprovalFormFields.validateDefinitions(json("{\"fields\":[]}")).get("fields")).isEmpty();

        String[] bad = {
            "{\"fields\":[],\"extra\":1}",
            "{\"retentionYears\":0,\"fields\":[]}",
            "{\"notes\":[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\",\"9\",\"10\",\"11\"]}",
            "{\"fields\":[{\"key\":\"1a\",\"label\":\"x\",\"type\":\"text\"}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"text\"},{\"key\":\"a\",\"label\":\"y\",\"type\":\"text\"}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"\",\"type\":\"text\"}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"image\"}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"select\",\"options\":[]}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"grid\",\"rows\":[\"r\"],\"columns\":[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\"]}]}",
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"cascade\",\"levels\":[\"a\"],\"tree\":[{\"label\":\"t\"}]}]}",
            // 깊이가 단계 수와 다름 (2단계인데 3단계 트리)
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"cascade\",\"levels\":[\"a\",\"b\"],\"tree\":[{\"label\":\"t\",\"children\":[{\"label\":\"u\",\"children\":[{\"label\":\"v\"}]}]}]}]}",
            // 말단이 비어 있음
            "{\"fields\":[{\"key\":\"a\",\"label\":\"x\",\"type\":\"cascade\",\"levels\":[\"a\",\"b\"],\"tree\":[{\"label\":\"t\"}]}]}",
        };
        for (String b : bad) {
            assertThatThrownBy(() -> ApprovalFormFields.validateDefinitions(json(b)))
                .as(b).isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> ApprovalFormFields.validateDefinitions(json("[]"))).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void gridCascadeRichtextValuesAndSummary() {
        List<JsonNode> d = ApprovalFormFields.definitions(OM, DESIGNED);
        Map<String, Object> v = ApprovalFormFields.validate(d, Map.of(
            "card", Map.of("0", Map.of("0", "홍길동", "1", " ")),
            "product", List.of("제어계측", "온도조절계", "TH500"),
            "body", "<p>안녕 <b>하세요</b></p><script>alert(1)</script>"), true);
        assertThat(v.get("card")).isEqualTo(Map.of("0", Map.of("0", "홍길동")));
        assertThat(v.get("body").toString()).doesNotContain("script").contains("<b>하세요</b>");
        assertThat(ApprovalFormFields.summary(d, v))
            .isEqualTo("명함:\n이름/한글: 홍길동\n제품: 제어계측 > 온도조절계 > TH500\n내용: 안녕 하세요");

        // 임시 저장: 경로 앞부분만 허용, 상신은 필수가 아니면 앞부분만 있어도 되지만 필수면 끝까지
        assertThat(ApprovalFormFields.validate(d, Map.of("product", List.of("제어계측")), false)).containsKey("product");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("card", Map.of("5", Map.of("0", "x"))), false))
            .hasMessageContaining("행·열");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("card", Map.of("0", Map.of("2", "x"))), false))
            .hasMessageContaining("행·열");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("card", Map.of("0", Map.of("0", "x".repeat(201)))), false))
            .hasMessageContaining("200자");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("product", List.of("없음")), false))
            .hasMessageContaining("선택할 수 없는 값");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("body", "x".repeat(200_001)), false))
            .hasMessageContaining("너무 깁니다");
        // 필수: 태그만 있는 richtext·빈 표는 빈 값
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("card", Map.of("0", Map.of("0", "a")), "body", "<p> </p>"), true))
            .hasMessageContaining("내용");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("body", "<p>x</p>"), true))
            .hasMessageContaining("명함");
    }

    @Test
    void cascadeRequiredNeedsFullPath() {
        List<JsonNode> d = ApprovalFormFields.definitions(OM,
            "{\"fields\":[{\"key\":\"p\",\"label\":\"제품\",\"type\":\"cascade\",\"required\":true,\"levels\":[\"a\",\"b\"],"
                + "\"tree\":[{\"label\":\"t\",\"children\":[{\"label\":\"u\"}]}]}]}");
        assertThatThrownBy(() -> ApprovalFormFields.validate(d, Map.of("p", List.of("t")), true)).hasMessageContaining("끝까지");
        assertThat(ApprovalFormFields.validate(d, Map.of("p", List.of("t", "u")), true)).containsKey("p");
    }

    @Test
    void sanitizerRemovesDangerousMarkupKeepsFormatting() {
        String out = RichTextSanitizer.sanitize(
            "<p style=\"color:#ff0000; text-align:center; background:url(http://x/a.png); width:expression(alert(1))\" onclick=\"x()\">a</p>"
                + "<img src=x onerror=alert(1)><script>alert(1)</script>"
                + "<a href=\"javascript:alert(1)\">bad</a><a href=\"https://ok.example\">ok</a>"
                + "<span style=\"background-color:rgb(1, 2, 3);color:red\">s</span>"
                + "<span style=\"background-image:url(javascript:1)\">t</span>"
                + "<table><tbody><tr><td colspan=\"2\">c</td></tr></tbody></table><ul><li>l</li></ul>");
        assertThat(out).doesNotContain("script", "onerror", "onclick", "javascript", "url(", "expression", "<img");
        assertThat(out).contains("color: #ff0000", "text-align: center", "background-color: rgb(1, 2, 3)", "<td colspan=\"2\">", "<li>l</li>", "rel=\"noopener noreferrer\"");
        assertThat(out).doesNotContain("color: red", "style=\"\"");
        assertThat(out).contains("https://ok.example").contains(">bad</a>");
        assertThat(RichTextSanitizer.plainText("<p>a<b>b</b></p>")).isEqualTo("ab");
    }

    @Test
    void plainPayloadStripsRichtextForPdf() {
        String payload = "{\"fields\":{\"body\":\"<p>안녕</p>\"},\"fieldDefs\":[{\"key\":\"body\",\"type\":\"richtext\"}]}";
        assertThat(ApprovalFormFields.plainPayload(OM, payload)).contains("\"body\":\"안녕\"").doesNotContain("<p>");
    }
}
