package com.groupware.runtime.approval;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 구조화 양식(schema_json.fields 가 객체 배열)의 입력값 검증·정규화·요약.
 * - 클라이언트가 보낸 값은 양식에 정의된 키만, 유형에 맞게 받는다 (모르는 키·형식 오류는 400).
 * - 필수 여부는 상신 때만 본다 (임시 저장은 일부만 채워도 된다).
 * - dateRange 의 사용일수는 서버가 계산한다 (클라이언트 값은 무시).
 */
final class ApprovalFormFields {

    private static final int TEXT_MAX = 200;
    private static final int TEXTAREA_MAX = 4000;
    private static final int RICHTEXT_MAX = 200_000;
    private static final Pattern KEY = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,39}$");
    private static final Set<String> TYPES = Set.of("text", "textarea", "select", "dateRange", "richtext", "grid", "cascade");
    private static final Set<String> SCHEMA_KEYS = Set.of("retentionYears", "notes", "fields");

    private ApprovalFormFields() {}

    /** 구조화 필드 정의. 옛 자유 양식({"fields":["title","content"]})이면 빈 목록 */
    static List<JsonNode> definitions(ObjectMapper om, String schemaJson) {
        List<JsonNode> out = new ArrayList<>();
        try {
            JsonNode fields = om.readTree(schemaJson == null ? "{}" : schemaJson).path("fields");
            for (JsonNode f : fields) if (f.isObject()) out.add(f);
        } catch (Exception e) {
            return List.of();
        }
        return out;
    }

    /** 입력값을 양식 정의에 맞춰 검증하고 정규화한 값(사용일수 포함)을 돌려준다 */
    static Map<String, Object> validate(List<JsonNode> defs, Object raw, boolean requireAll) {
        Map<?, ?> input = raw instanceof Map<?, ?> m ? m : Map.of();
        for (Object key : input.keySet()) {
            if (defs.stream().noneMatch(d -> d.path("key").asText().equals(String.valueOf(key)))) {
                throw bad("양식에 없는 항목입니다: " + key);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (JsonNode d : defs) {
            String key = d.path("key").asText();
            String label = d.path("label").asText(key);
            Object v = input.get(key);
            switch (d.path("type").asText()) {
                case "dateRange" -> {
                    Map<String, Object> range = dateRange(d, label, v, input);
                    if (range != null) out.put(key, range);
                }
                case "select" -> {
                    String s = text(v, label, TEXT_MAX);
                    if (s != null) {
                        boolean known = false;
                        for (JsonNode o : d.path("options")) known |= o.asText().equals(s);
                        if (!known) throw bad(label + ": 선택할 수 없는 값입니다.");
                        out.put(key, s);
                    }
                }
                case "textarea" -> putText(out, key, text(v, label, TEXTAREA_MAX));
                case "richtext" -> {
                    if (v != null) {
                        if (!(v instanceof String h)) throw bad(label + ": 형식이 올바르지 않습니다.");
                        if (h.length() > RICHTEXT_MAX) throw bad(label + ": 내용이 너무 깁니다.");
                        String clean = RichTextSanitizer.sanitize(h);
                        if (!RichTextSanitizer.plainText(clean).isBlank()) out.put(key, clean);
                    }
                }
                case "grid" -> putIf(out, key, grid(d, label, v));
                case "cascade" -> putIf(out, key, cascade(d, label, v, requireAll && d.path("required").asBoolean(false)));
                default -> putText(out, key, text(v, label, TEXT_MAX));
            }
            if (requireAll && d.path("required").asBoolean(false) && !out.containsKey(key)) {
                throw bad(label + "을(를) 입력하세요.");
            }
        }
        return out;
    }

    /** PDF 용: 문서 payload 의 richtext 값을 평문으로 바꾼 JSON 문자열 (원본 HTML 을 PDF 에 싣지 않는다) */
    static String plainPayload(ObjectMapper om, String payloadJson) {
        try {
            JsonNode root = om.readTree(payloadJson);
            if (root instanceof ObjectNode payload && payload.path("fields") instanceof ObjectNode fields) {
                for (JsonNode d : payload.path("fieldDefs")) {
                    String key = d.path("key").asText();
                    if ("richtext".equals(d.path("type").asText()) && fields.has(key)) fields.put(key, RichTextSanitizer.plainText(fields.path(key).asText()));
                }
            }
            return root.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 메일·PDF 용 한 줄씩 요약: "휴가 종류: 연차" */
    static String summary(List<JsonNode> defs, Map<String, Object> values) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode d : defs) {
            Object v = values.get(d.path("key").asText());
            if (v == null) continue;
            String type = d.path("type").asText();
            if ("richtext".equals(type)) {
                String t = RichTextSanitizer.plainText(String.valueOf(v));
                sb.append(d.path("label").asText()).append(": ").append(t.length() > 500 ? t.substring(0, 500) + "…" : t).append('\n');
                continue;
            }
            if ("grid".equals(type) && v instanceof Map<?, ?> g) {
                sb.append(d.path("label").asText()).append(":\n");
                for (var re : g.entrySet()) {
                    String rl = d.path("rows").path(Integer.parseInt(String.valueOf(re.getKey()))).asText();
                    for (var ce : ((Map<?, ?>) re.getValue()).entrySet()) {
                        String cl = d.path("columns").path(Integer.parseInt(String.valueOf(ce.getKey()))).asText();
                        sb.append(rl).append('/').append(cl).append(": ").append(ce.getValue()).append('\n');
                    }
                }
                continue;
            }
            if ("cascade".equals(type) && v instanceof List<?> path) {
                sb.append(d.path("label").asText()).append(": ").append(String.join(" > ", path.stream().map(String::valueOf).toList())).append('\n');
                continue;
            }
            String shown = v instanceof Map<?, ?> r
                ? r.get("from") + " ~ " + r.get("to") + (r.get("days") != null ? " (" + formatDays(((Number) r.get("days")).doubleValue()) + "일)" : "")
                : String.valueOf(v);
            sb.append(d.path("label").asText()).append(": ").append(shown).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * 사용일수: 시작~종료(포함)의 평일 수, 반차면 0.5.
     * shortcut: 공휴일은 빼지 않는다, 사내 휴일 달력이 생기면 그 날짜를 빼도록 바꾼다.
     */
    static double businessDays(LocalDate from, LocalDate to, boolean halfDay) {
        if (halfDay) return 0.5;
        int days = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) days++;
        }
        return days;
    }

    static String formatDays(double days) {
        return days == Math.floor(days) ? String.valueOf((long) days) : String.valueOf(days);
    }

    private static void putIf(Map<String, Object> out, String key, Object v) {
        if (v != null) out.put(key, v);
    }

    private static Map<String, Object> grid(JsonNode d, String label, Object v) {
        if (v == null) return null;
        if (!(v instanceof Map<?, ?> rowsIn)) throw bad(label + ": 형식이 올바르지 않습니다.");
        Map<String, Object> out = new LinkedHashMap<>();
        for (var re : rowsIn.entrySet()) {
            int r = index(re.getKey(), d.path("rows").size(), label);
            if (!(re.getValue() instanceof Map<?, ?> cells)) throw bad(label + ": 형식이 올바르지 않습니다.");
            Map<String, Object> rowOut = new LinkedHashMap<>();
            for (var ce : cells.entrySet()) {
                int c = index(ce.getKey(), d.path("columns").size(), label);
                String t = text(ce.getValue(), label, TEXT_MAX);
                if (t != null) rowOut.put(String.valueOf(c), t);
            }
            if (!rowOut.isEmpty()) out.put(String.valueOf(r), rowOut);
        }
        return out.isEmpty() ? null : out;
    }

    private static int index(Object k, int size, String label) {
        String ks = String.valueOf(k);
        try {
            int i = Integer.parseInt(ks);
            if (i >= 0 && i < size && String.valueOf(i).equals(ks)) return i;
        } catch (NumberFormatException ignored) {
            // 아래에서 400
        }
        throw bad(label + ": 표의 행·열 번호가 올바르지 않습니다.");
    }

    private static List<String> cascade(JsonNode d, String label, Object v, boolean needFull) {
        if (v == null) return null;
        if (!(v instanceof List<?> path)) throw bad(label + ": 형식이 올바르지 않습니다.");
        int levels = d.path("levels").size();
        if (path.size() > levels) throw bad(label + ": 선택 단계가 너무 많습니다.");
        List<String> out = new ArrayList<>();
        JsonNode nodes = d.path("tree");
        for (Object o : path) {
            if (!(o instanceof String s)) throw bad(label + ": 형식이 올바르지 않습니다.");
            JsonNode hit = null;
            for (JsonNode n : nodes) if (n.path("label").asText().equals(s)) hit = n;
            if (hit == null) throw bad(label + ": 선택할 수 없는 값입니다.");
            out.add(s);
            nodes = hit.path("children");
        }
        if (out.isEmpty()) return null;
        if (needFull && out.size() < levels) throw bad(label + "을(를) 끝까지 선택하세요.");
        return out;
    }

    /**
     * 관리자가 보낸 양식 정의(schema)를 검증·정규화한다. 허용 범위를 벗어나면 400.
     * 최상위는 retentionYears·notes·fields 만 허용한다.
     */
    static ObjectNode validateDefinitions(JsonNode schema) {
        if (schema == null || !schema.isObject()) throw bad("양식 정의 형식이 올바르지 않습니다.");
        schema.fieldNames().forEachRemaining(n -> {
            if (!SCHEMA_KEYS.contains(n)) throw bad("양식 정의에 허용되지 않는 항목이 있습니다: " + n);
        });
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        JsonNode ret = schema.get("retentionYears");
        if (ret != null && !ret.isNull()) {
            if (!ret.isInt() || ret.asInt() < 1 || ret.asInt() > 99) throw bad("보존 연한은 1~99 사이 정수여야 합니다.");
            out.put("retentionYears", ret.asInt());
        }
        JsonNode notes = schema.get("notes");
        if (notes != null && !notes.isNull()) {
            if (!notes.isArray() || notes.size() > 10) throw bad("안내 문구는 최대 10개까지 입력할 수 있습니다.");
            ArrayNode a = out.putArray("notes");
            for (JsonNode n : notes) a.add(str(n, "안내 문구", 1, 200));
        }
        JsonNode fields = schema.get("fields");
        ArrayNode fa = out.putArray("fields");
        if (fields == null || fields.isNull()) return out;
        if (!fields.isArray() || fields.size() > 40) throw bad("항목은 최대 40개까지 만들 수 있습니다.");
        Set<String> keys = new HashSet<>();
        for (JsonNode f : fields) {
            if (!f.isObject()) throw bad("항목 정의 형식이 올바르지 않습니다.");
            String key = f.path("key").asText("");
            if (!KEY.matcher(key).matches()) throw bad("항목 키가 올바르지 않습니다(영문으로 시작, 영문·숫자·_ 40자 이내): " + key);
            if (!keys.add(key)) throw bad("항목 키가 중복되었습니다: " + key);
            ObjectNode o = fa.addObject();
            o.put("key", key);
            o.put("label", str(f.get("label"), "항목 이름", 1, 50));
            String type = f.path("type").asText("");
            if (!TYPES.contains(type)) throw bad("지원하지 않는 항목 유형입니다: " + type);
            o.put("type", type);
            o.put("required", flag(f, "required"));
            o.put("inline", flag(f, "inline"));
            switch (type) {
                case "select" -> o.set("options", strings(f.get("options"), "선택 목록", 1, 100, 100));
                case "dateRange" -> {
                    o.put("countDays", flag(f, "countDays"));
                    String hf = f.path("halfDayField").asText("");
                    if (!hf.isEmpty()) {
                        if (!KEY.matcher(hf).matches()) throw bad("반차 항목 키가 올바르지 않습니다.");
                        o.put("halfDayField", hf);
                        o.set("halfDayOptions", strings(f.get("halfDayOptions"), "반차 선택값", 0, 10, 100));
                    }
                }
                case "grid" -> {
                    o.set("rows", strings(f.get("rows"), "표의 행", 1, 30, 50));
                    o.set("columns", strings(f.get("columns"), "표의 열", 1, 6, 50));
                }
                case "cascade" -> {
                    ArrayNode levels = strings(f.get("levels"), "연결 목록 단계", 2, 4, 50);
                    o.set("levels", levels);
                    o.set("tree", tree(f.get("tree"), 1, levels.size(), new int[1]));
                }
                default -> { }
            }
        }
        return out;
    }

    private static ArrayNode tree(JsonNode nodes, int depth, int levels, int[] count) {
        if (nodes == null || !nodes.isArray() || nodes.isEmpty()) throw bad("연결 목록의 하위 항목이 비어 있습니다.");
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        for (JsonNode n : nodes) {
            if (++count[0] > 2000) throw bad("연결 목록은 최대 2000개 항목까지 가능합니다.");
            ObjectNode o = out.addObject();
            o.put("label", str(n.get("label"), "연결 목록 항목", 1, 100));
            if (depth < levels) o.set("children", tree(n.get("children"), depth + 1, levels, count));
            else if (n.path("children").size() > 0) throw bad("연결 목록의 깊이가 단계 수와 맞지 않습니다.");
        }
        return out;
    }

    private static ArrayNode strings(JsonNode n, String what, int min, int max, int len) {
        if (n == null || !n.isArray() || n.size() < min || n.size() > max) throw bad(what + "은(는) " + min + "~" + max + "개여야 합니다.");
        ArrayNode a = JsonNodeFactory.instance.arrayNode();
        for (JsonNode e : n) a.add(str(e, what, 1, len));
        return a;
    }

    private static String str(JsonNode n, String what, int min, int max) {
        if (n == null || !n.isTextual()) throw bad(what + " 형식이 올바르지 않습니다.");
        String t = n.asText().trim();
        if (t.length() < min || t.length() > max) throw bad(what + "은(는) " + min + "~" + max + "자여야 합니다.");
        return t;
    }

    private static boolean flag(JsonNode f, String name) {
        JsonNode b = f.get(name);
        if (b != null && !b.isNull() && !b.isBoolean()) throw bad(name + " 값이 올바르지 않습니다.");
        return b != null && b.asBoolean(false);
    }

    private static Map<String, Object> dateRange(JsonNode d, String label, Object v, Map<?, ?> input) {
        if (v == null) return null;
        if (!(v instanceof Map<?, ?> r)) throw bad(label + ": 형식이 올바르지 않습니다.");
        LocalDate from = date(r.get("from"), label);
        if (from == null) return null;
        boolean half = false;
        String halfField = d.path("halfDayField").asText("");
        if (!halfField.isEmpty()) {
            Object chosen = input.get(halfField);
            for (JsonNode o : d.path("halfDayOptions")) half |= o.asText().equals(String.valueOf(chosen));
        }
        LocalDate to = half ? from : date(r.get("to"), label);
        if (to == null) to = from;
        if (to.isBefore(from)) throw bad(label + ": 종료일이 시작일보다 앞섭니다.");
        if (from.plusDays(366).isBefore(to)) throw bad(label + ": 기간은 1년을 넘을 수 없습니다.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        if (d.path("countDays").asBoolean(false)) out.put("days", businessDays(from, to, half));
        return out;
    }

    private static LocalDate date(Object v, String label) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try {
            return LocalDate.parse(String.valueOf(v));
        } catch (DateTimeParseException e) {
            throw bad(label + ": 날짜 형식이 올바르지 않습니다 (YYYY-MM-DD).");
        }
    }

    private static String text(Object v, String label, int max) {
        if (v == null) return null;
        if (!(v instanceof String s)) throw bad(label + ": 형식이 올바르지 않습니다.");
        String t = s.trim();
        if (t.length() > max) throw bad(label + ": " + max + "자를 넘을 수 없습니다.");
        return t.isEmpty() ? null : t;
    }

    private static void putText(Map<String, Object> out, String key, String v) {
        if (v != null) out.put(key, v);
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
