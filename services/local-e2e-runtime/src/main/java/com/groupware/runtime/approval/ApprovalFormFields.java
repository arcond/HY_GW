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
public final class ApprovalFormFields {

    private static final int TEXT_MAX = 200;
    private static final int TEXTAREA_MAX = 4000;
    private static final int RICHTEXT_MAX = 200_000;
    private static final Pattern KEY = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,49}$");
    // 계약 docs/contracts/field_schema.json (schemaVersion 2). S02에서 number~label 추가
    private static final Set<String> TYPES = Set.of("text", "textarea", "select", "dateRange", "richtext", "grid", "cascade",
        "number", "date", "user", "dept", "file", "app_lookup", "label");
    private static final Set<String> SCHEMA_KEYS = Set.of("schemaVersion", "retentionYears", "notes", "fields", "layout", "permissions");
    private static final Set<String> GRID_COLUMN_TYPES = Set.of("text", "number", "date", "select");
    /** app_lookup 조회 대상: 서버에 허용 쿼리가 있는 것만 (works_item·project 는 해당 앱이 생길 때 추가) */
    static final Set<String> LOOKUP_SOURCES = Set.of("approval_document", "erp_user", "erp_department");
    private static final Set<String> LOOKUP_DOC_STATUSES = Set.of("APPROVED", "IN_PROGRESS", "REJECTED");
    private static final Set<String> LOOKUP_COPY_ATTRS = Set.of("id", "display");
    private static final Pattern REF_ID = Pattern.compile("^[A-Za-z0-9._@-]{1,64}$");
    private static final Pattern STAGE = Pattern.compile("^(DRAFT|APPROVAL|AGREEMENT|REFERENCE|VIEWER|STEP:[1-9][0-9]?)$");
    private static final Pattern ROLE = Pattern.compile("^[A-Z][A-Z0-9_]{0,49}$");
    private static final Set<String> ACCESS = Set.of("editable", "readonly", "hidden");
    private static final int MAX_FILES = 10;
    private static final int MAX_LOOKUP_ITEMS = 20;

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
                case "number" -> putIf(out, key, number(v, label, d));
                case "date" -> {
                    LocalDate day = date(v, label);
                    if (day != null) out.put(key, day.toString());
                }
                // user·dept·app_lookup 은 id 만 받는다. 존재·같은 법인·조회 권한과 표시 이름은 ApprovalLookupController.resolveRefs 가 DB로 채운다
                case "user", "dept" -> putIf(out, key, ref(v, label, null));
                case "app_lookup" -> putIf(out, key, lookupValue(v, label, d.path("lookup")));
                // file 은 이 문서의 첨부 번호만 (업로드는 결재 첨부 API = AttachmentValidator 를 거친다)
                case "file" -> putIf(out, key, fileIds(v, label, d.path("file").path("maxFiles").asInt(MAX_FILES)));
                case "label" -> {
                    if (v != null) throw bad(label + ": 입력할 수 없는 항목입니다.");
                }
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
            String text = valueText(d, values.get(d.path("key").asText()));
            if (text == null) continue;
            boolean multiLine = "grid".equals(d.path("type").asText());
            sb.append(d.path("label").asText()).append(multiLine ? ":\n" : ": ").append(text).append('\n');
        }
        return sb.toString().trim();
    }

    /** 한 항목 값을 사람이 읽는 글로 (메일 요약·PDF 칸 공용). 값이 없으면 null. grid 는 "행/열: 값" 여러 줄 */
    static String valueText(JsonNode d, Object v) {
        if (v == null) return null;
        String type = d.path("type").asText();
        if ("richtext".equals(type)) {
            String t = RichTextSanitizer.plainText(String.valueOf(v));
            return t.length() > 500 ? t.substring(0, 500) + "…" : t;
        }
        if ("grid".equals(type) && v instanceof Map<?, ?> g) {
            StringBuilder sb = new StringBuilder();
            for (var re : g.entrySet()) {
                int r = Integer.parseInt(String.valueOf(re.getKey()));
                // v1 은 행 이름 목록, v2 는 행 수(정수)라 행 번호로 표시
                String rl = d.path("rows").isInt() ? String.valueOf(r + 1) : d.path("rows").path(r).asText();
                for (var ce : ((Map<?, ?>) re.getValue()).entrySet()) {
                    JsonNode col = d.path("columns").path(Integer.parseInt(String.valueOf(ce.getKey())));
                    String cl = col.isObject() ? col.path("label").asText() : col.asText();
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(rl).append('/').append(cl).append(": ").append(ce.getValue());
                }
            }
            return sb.toString();
        }
        if ("cascade".equals(type) && v instanceof List<?> path) {
            return String.join(" > ", path.stream().map(String::valueOf).toList());
        }
        if ("file".equals(type) && v instanceof List<?> files) {
            return "첨부 " + files.size() + "개";
        }
        if (v instanceof Map<?, ?> ref && ref.containsKey("id")) v = List.of(ref);
        if (v instanceof List<?> refs) {
            // user·dept·app_lookup: 서버가 채운 표시 이름
            return String.join(", ", refs.stream().map(x -> x instanceof Map<?, ?> m ? String.valueOf(m.get("display")) : String.valueOf(x)).toList());
        }
        return v instanceof Map<?, ?> r
            ? r.get("from") + " ~ " + r.get("to") + (r.get("days") != null ? " (" + formatDays(((Number) r.get("days")).doubleValue()) + "일)" : "")
            : String.valueOf(v);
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
        JsonNode rows = d.path("rows");
        // v1: 행 이름 목록, v2: 행 수 (0 이면 최대 100행까지 자유 입력)
        int rowCount = rows.isInt() ? (rows.asInt() == 0 ? 100 : rows.asInt()) : rows.size();
        for (var re : rowsIn.entrySet()) {
            int r = index(re.getKey(), rowCount, label);
            if (!(re.getValue() instanceof Map<?, ?> cells)) throw bad(label + ": 형식이 올바르지 않습니다.");
            Map<String, Object> rowOut = new LinkedHashMap<>();
            for (var ce : cells.entrySet()) {
                int c = index(ce.getKey(), d.path("columns").size(), label);
                // v2 열 정의(객체)는 열 유형대로 검증, v1(문자열 열)은 글자
                JsonNode col = d.path("columns").path(c);
                Object t = switch (col.path("type").asText("text")) {
                    case "number" -> number(ce.getValue(), label, col);
                    case "date" -> {
                        LocalDate day = date(ce.getValue(), label);
                        yield day == null ? null : day.toString();
                    }
                    case "select" -> {
                        String s = text(ce.getValue(), label, TEXT_MAX);
                        boolean known = s == null;
                        for (JsonNode o : col.path("options")) known |= o.asText().equals(s);
                        if (!known) throw bad(label + ": 선택할 수 없는 값입니다.");
                        yield s;
                    }
                    default -> text(ce.getValue(), label, TEXT_MAX);
                };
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
    public static ObjectNode validateDefinitions(JsonNode schema) {
        if (schema == null || !schema.isObject()) throw bad("양식 정의 형식이 올바르지 않습니다.");
        schema.fieldNames().forEachRemaining(n -> {
            if (!SCHEMA_KEYS.contains(n)) throw bad("양식 정의에 허용되지 않는 항목이 있습니다: " + n);
        });
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        // schemaVersion 이 없으면 1(현행). 1 이면 출력도 예전과 같게 schemaVersion 을 붙이지 않는다
        int version = 1;
        JsonNode sv = schema.get("schemaVersion");
        if (sv != null && !sv.isNull()) {
            if (!sv.isInt() || (sv.asInt() != 1 && sv.asInt() != 2)) throw bad("schemaVersion 은 1 또는 2 입니다.");
            version = sv.asInt();
            out.put("schemaVersion", version);
        }
        if (version == 1 && (schema.hasNonNull("layout") || schema.hasNonNull("permissions"))) {
            throw bad("배치(layout)·단계 권한(permissions)은 schemaVersion 2 양식에서만 쓸 수 있습니다.");
        }
        JsonNode ret = schema.get("retentionYears");
        if (ret != null && !ret.isNull()) {
            if (!ret.isInt() || ret.asInt() < 1 || ret.asInt() > 99) throw bad("보존 연한은 1~99 사이 정수여야 합니다.");
            out.put("retentionYears", ret.asInt());
        }
        JsonNode notes = schema.get("notes");
        if (notes != null && !notes.isNull()) {
            if (!notes.isArray() || notes.size() > 10) throw bad("안내 문구는 최대 10개까지 입력할 수 있습니다.");
            ArrayNode a = out.putArray("notes");
            for (JsonNode n : notes) a.add(str(n, "안내 문구", 1, 500));
        }
        JsonNode fields = schema.get("fields");
        ArrayNode fa = out.putArray("fields");
        if (fields != null && !fields.isNull() && (!fields.isArray() || fields.size() > 200)) throw bad("항목은 최대 200개까지 만들 수 있습니다.");
        Set<String> keys = new HashSet<>();
        List<JsonNode> copyTargets = new ArrayList<>();
        for (JsonNode f : fields == null ? JsonNodeFactory.instance.arrayNode() : fields) {
            if (!f.isObject()) throw bad("항목 정의 형식이 올바르지 않습니다.");
            String key = f.path("key").asText("");
            if (!KEY.matcher(key).matches()) throw bad("항목 키가 올바르지 않습니다(영문으로 시작, 영문·숫자·_ 50자 이내): " + key);
            if (!keys.add(key)) throw bad("항목 키가 중복되었습니다: " + key);
            ObjectNode o = fa.addObject();
            o.put("key", key);
            o.put("label", str(f.get("label"), "항목 이름", 1, 100));
            String type = f.path("type").asText("");
            if (!TYPES.contains(type)) throw bad("지원하지 않는 항목 유형입니다: " + type);
            o.put("type", type);
            o.put("required", flag(f, "required") && !"label".equals(type));
            o.put("inline", flag(f, "inline"));
            if (f.hasNonNull("placeholder")) o.put("placeholder", str(f.get("placeholder"), "입력 안내", 1, 200));
            if (f.hasNonNull("help")) o.put("help", str(f.get("help"), "도움말", 1, 500));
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
                    // v1: 행·열 이름 목록 / v2(계약): 행 수(정수)와 열 정의(객체). 기존 양식이 깨지지 않게 둘 다 받는다
                    JsonNode rows = f.get("rows");
                    if (rows != null && rows.isInt()) {
                        if (rows.asInt() < 0 || rows.asInt() > 100) throw bad("표의 행 수는 0~100 이어야 합니다.");
                        o.put("rows", rows.asInt());
                    } else {
                        o.set("rows", strings(rows, "표의 행", 1, 30, 50));
                    }
                    o.set("columns", gridColumns(f.get("columns")));
                }
                case "cascade" -> {
                    ArrayNode levels = strings(f.get("levels"), "연결 목록 단계", 2, 4, 50);
                    o.set("levels", levels);
                    o.set("tree", tree(f.get("tree"), 1, levels.size(), new int[1]));
                }
                case "number" -> {
                    if (f.hasNonNull("min")) o.put("min", decimal(f.get("min"), "최솟값"));
                    if (f.hasNonNull("max")) o.put("max", decimal(f.get("max"), "최댓값"));
                    if (o.has("min") && o.has("max") && o.get("min").decimalValue().compareTo(o.get("max").decimalValue()) > 0) {
                        throw bad(o.get("label").asText() + ": 최솟값이 최댓값보다 큽니다.");
                    }
                }
                case "file" -> {
                    // 개수만 줄일 수 있다. 허용 형식·크기는 AttachmentValidator 고정값 (양식으로 넓힐 수 없음)
                    JsonNode mf = f.path("file").path("maxFiles");
                    int maxFiles = mf.isMissingNode() || mf.isNull() ? MAX_FILES : mf.asInt(-1);
                    if (!mf.isMissingNode() && !mf.isNull() && !mf.isInt() || maxFiles < 1 || maxFiles > MAX_FILES) {
                        throw bad(o.get("label").asText() + ": 첨부 개수는 1~" + MAX_FILES + "개입니다.");
                    }
                    o.putObject("file").put("maxFiles", maxFiles);
                }
                case "app_lookup" -> {
                    ObjectNode lookup = lookupDefinition(f.get("lookup"));
                    o.set("lookup", lookup);
                    if (lookup.has("copyFields")) copyTargets.add(lookup.get("copyFields"));
                }
                default -> { }
            }
        }
        for (JsonNode copy : copyTargets) {
            copy.fieldNames().forEachRemaining(target -> {
                if (!keys.contains(target)) throw bad("조회 값 복사 대상 항목이 없습니다: " + target);
            });
        }
        if (schema.hasNonNull("layout")) out.set("layout", layout(schema.get("layout"), keys));
        if (schema.hasNonNull("permissions")) out.set("permissions", permissions(schema.get("permissions"), keys));
        return out;
    }

    private static ArrayNode gridColumns(JsonNode cols) {
        if (cols == null || !cols.isArray() || cols.isEmpty() || cols.size() > 6) throw bad("표의 열은 1~6개여야 합니다.");
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        Set<String> colKeys = new HashSet<>();
        for (JsonNode c : cols) {
            if (c.isTextual()) {
                out.add(str(c, "표의 열", 1, 50));
                continue;
            }
            if (!c.isObject()) throw bad("표의 열 형식이 올바르지 않습니다.");
            ObjectNode co = out.addObject();
            String key = c.path("key").asText("");
            if (!KEY.matcher(key).matches() || !colKeys.add(key)) throw bad("표의 열 키가 올바르지 않거나 중복되었습니다: " + key);
            co.put("key", key);
            co.put("label", str(c.get("label"), "표의 열", 1, 50));
            String type = c.path("type").asText("text");
            if (!GRID_COLUMN_TYPES.contains(type)) throw bad("표의 열 유형이 올바르지 않습니다: " + type);
            co.put("type", type);
            if ("select".equals(type)) co.set("options", strings(c.get("options"), "표의 열 선택 목록", 1, 100, 100));
            co.put("sum", flag(c, "sum") && "number".equals(type));
        }
        return out;
    }

    /** app_lookup 정의: source 는 허용 목록만, filter 는 서버 상수 조건 이름만 (임의 SQL·컬럼 지정 불가) */
    private static ObjectNode lookupDefinition(JsonNode l) {
        if (l == null || !l.isObject()) throw bad("조회 항목에는 조회 정의(lookup)가 필요합니다.");
        String source = l.path("source").asText("");
        if (!LOOKUP_SOURCES.contains(source)) throw bad("지원하지 않는 조회 대상입니다: " + source);
        ObjectNode o = JsonNodeFactory.instance.objectNode();
        o.put("source", source);
        JsonNode filter = l.get("filter");
        if (filter != null && !filter.isNull() && !(filter.isObject() && filter.isEmpty())) {
            if (!"approval_document".equals(source) || !filter.isObject() || filter.size() != 1
                || !LOOKUP_DOC_STATUSES.contains(filter.path("status").asText(""))) {
                throw bad("허용되지 않는 조회 조건입니다.");
            }
            o.putObject("filter").put("status", filter.path("status").asText());
        }
        if (l.hasNonNull("displayFields")) o.set("displayFields", strings(l.get("displayFields"), "표시 항목", 0, 5, 50));
        o.put("multiple", flag(l, "multiple"));
        JsonNode copy = l.get("copyFields");
        if (copy != null && !copy.isNull()) {
            if (!copy.isObject() || copy.size() > 20) throw bad("조회 값 복사 정의가 올바르지 않습니다.");
            ObjectNode co = o.putObject("copyFields");
            copy.fields().forEachRemaining(e -> {
                if (!KEY.matcher(e.getKey()).matches() || !LOOKUP_COPY_ATTRS.contains(e.getValue().asText(""))) {
                    throw bad("조회 값 복사 정의가 올바르지 않습니다: " + e.getKey());
                }
                co.put(e.getKey(), e.getValue().asText());
            });
        }
        return o;
    }

    /** 종이 양식 배치: 모든 항목이 정확히 한 번 놓여야 한다 (배치에 없는 필수 항목이 화면에서 사라지는 것 방지) */
    private static ObjectNode layout(JsonNode l, Set<String> keys) {
        if (!l.isObject()) throw bad("배치(layout) 형식이 올바르지 않습니다.");
        ObjectNode o = JsonNodeFactory.instance.objectNode();
        String paper = l.path("paper").asText("A4");
        if (!"A4".equals(paper) && !"A4_LANDSCAPE".equals(paper)) throw bad("용지는 A4 또는 A4_LANDSCAPE 입니다.");
        o.put("paper", paper);
        JsonNode h = l.get("header");
        if (h != null && !h.isNull()) {
            if (!h.isObject()) throw bad("머리글 형식이 올바르지 않습니다.");
            ObjectNode ho = o.putObject("header");
            if (h.hasNonNull("title")) ho.put("title", str(h.get("title"), "양식 제목", 1, 100));
            ho.put("showApprovalBox", !h.hasNonNull("showApprovalBox") || flag(h, "showApprovalBox"));
            ho.put("showDocNo", !h.hasNonNull("showDocNo") || flag(h, "showDocNo"));
        }
        JsonNode sections = l.get("sections");
        if (sections == null || !sections.isArray() || sections.size() > 30) throw bad("배치 구역은 최대 30개입니다.");
        Set<String> placed = new HashSet<>();
        ArrayNode so = o.putArray("sections");
        for (JsonNode s : sections) {
            if (!s.isObject()) throw bad("배치 구역 형식이 올바르지 않습니다.");
            ObjectNode sec = so.addObject();
            if (s.hasNonNull("title")) sec.put("title", str(s.get("title"), "구역 제목", 1, 100));
            int columns = s.hasNonNull("columns") ? s.get("columns").asInt(-1) : 2;
            if (s.hasNonNull("columns") && !s.get("columns").isInt() || columns < 1 || columns > 4) throw bad("구역의 열 수는 1~4 입니다.");
            sec.put("columns", columns);
            JsonNode rows = s.get("rows");
            if (rows == null || !rows.isArray() || rows.size() > 100) throw bad("구역의 줄은 최대 100개입니다.");
            ArrayNode ro = sec.putArray("rows");
            for (JsonNode row : rows) {
                if (!row.isArray() || row.isEmpty()) throw bad("배치 줄 형식이 올바르지 않습니다.");
                ArrayNode cells = ro.addArray();
                int width = 0;
                for (JsonNode cell : row) {
                    String field = cell.path("field").asText("");
                    if (!keys.contains(field)) throw bad("배치가 없는 항목을 가리킵니다: " + field);
                    if (!placed.add(field)) throw bad("항목이 배치에 두 번 놓였습니다: " + field);
                    int span = cell.hasNonNull("span") ? cell.get("span").asInt(-1) : 1;
                    if (span < 1 || span > columns) throw bad("칸 너비(span)는 1~" + columns + " 입니다: " + field);
                    width += span;
                    cells.addObject().put("field", field).put("span", span);
                }
                if (width > columns) throw bad("한 줄의 칸 너비 합이 구역의 열 수보다 큽니다.");
            }
        }
        for (String k : keys) if (!placed.contains(k)) throw bad("배치에 놓이지 않은 항목이 있습니다: " + k);
        return o;
    }

    /** 단계별 필드 권한. 서버가 저장·결재 처리 때 다시 강제한다 (ApprovalFormAccess) */
    private static ArrayNode permissions(JsonNode p, Set<String> keys) {
        if (!p.isArray() || p.size() > 100) throw bad("단계 권한은 최대 100개입니다.");
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        for (JsonNode r : p) {
            if (!r.isObject()) throw bad("단계 권한 형식이 올바르지 않습니다.");
            String stage = r.path("stage").asText("");
            if (!STAGE.matcher(stage).matches()) throw bad("단계 권한의 단계가 올바르지 않습니다: " + stage);
            String access = r.path("access").asText("");
            if (!ACCESS.contains(access)) throw bad("단계 권한은 editable·readonly·hidden 중 하나입니다: " + access);
            ObjectNode o = out.addObject();
            o.put("stage", stage);
            if (r.hasNonNull("role")) {
                String role = r.get("role").asText("");
                if (!ROLE.matcher(role).matches()) throw bad("단계 권한의 역할이 올바르지 않습니다: " + role);
                o.put("role", role);
            }
            JsonNode fs = r.get("fields");
            if (fs == null || !fs.isArray() || fs.isEmpty()) throw bad("단계 권한에는 항목이 하나 이상 필요합니다.");
            ArrayNode fo = o.putArray("fields");
            for (JsonNode f : fs) {
                if (!keys.contains(f.asText())) throw bad("단계 권한이 없는 항목을 가리킵니다: " + f.asText());
                fo.add(f.asText());
            }
            o.put("access", access);
        }
        return out;
    }

    /**
     * v2 양식의 배치·단계 권한 스냅샷 (문서 payload 에 fieldDefs 와 함께 저장).
     * 옛 문서·v1 양식이면 빈 맵이라 payload 모양이 예전과 같다.
     */
    static Map<String, Object> snapshotExtras(ObjectMapper om, String schemaJson) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            JsonNode schema = om.readTree(schemaJson == null ? "{}" : schemaJson);
            if (schema.path("schemaVersion").asInt(1) != 2) return out;
            out.put("formSchemaVersion", 2);
            if (schema.has("layout")) out.put("formLayout", schema.get("layout"));
            if (schema.has("permissions")) out.put("formPermissions", schema.get("permissions"));
        } catch (Exception e) {
            return Map.of();
        }
        return out;
    }

    private static java.math.BigDecimal decimal(JsonNode n, String what) {
        if (!n.isNumber()) throw bad(what + " 형식이 올바르지 않습니다.");
        return n.decimalValue();
    }

    private static java.math.BigDecimal number(Object v, String label, JsonNode d) {
        if (v == null || (v instanceof String s && s.isBlank())) return null;
        java.math.BigDecimal n;
        try {
            n = v instanceof Number num ? new java.math.BigDecimal(num.toString()) : new java.math.BigDecimal(String.valueOf(v).trim().replace(",", ""));
        } catch (NumberFormatException e) {
            throw bad(label + ": 숫자 형식이 올바르지 않습니다.");
        }
        if (n.abs().compareTo(new java.math.BigDecimal("1e15")) >= 0) throw bad(label + ": 숫자가 너무 큽니다.");
        if (d.hasNonNull("min") && n.compareTo(d.get("min").decimalValue()) < 0) throw bad(label + ": " + d.get("min").decimalValue().toPlainString() + " 이상이어야 합니다.");
        if (d.hasNonNull("max") && n.compareTo(d.get("max").decimalValue()) > 0) throw bad(label + ": " + d.get("max").decimalValue().toPlainString() + " 이하여야 합니다.");
        return n.stripTrailingZeros().scale() < 0 ? n.setScale(0) : n.stripTrailingZeros();
    }

    /** {id} 참조 값 (user·dept·app_lookup). 문자열 id 또는 {"id":...} 를 받는다. display 등 다른 값은 버린다 (서버가 채움) */
    private static Map<String, Object> ref(Object v, String label, String source) {
        if (v == null || (v instanceof String s && s.isBlank())) return null;
        Object id = v instanceof Map<?, ?> m ? m.get("id") : v;
        String ids = id instanceof Number || id instanceof String ? String.valueOf(id).trim() : "";
        if (!REF_ID.matcher(ids).matches()) throw bad(label + ": 선택 값이 올바르지 않습니다.");
        Map<String, Object> out = new LinkedHashMap<>();
        if (source != null) out.put("source", source);
        out.put("id", ids);
        return out;
    }

    private static Object lookupValue(Object v, String label, JsonNode lookup) {
        String source = lookup.path("source").asText();
        if (!lookup.path("multiple").asBoolean(false)) return ref(v instanceof List<?> l && l.size() == 1 ? l.get(0) : v, label, source);
        if (v == null) return null;
        if (!(v instanceof List<?> items) || items.size() > MAX_LOOKUP_ITEMS) throw bad(label + ": 최대 " + MAX_LOOKUP_ITEMS + "개까지 고를 수 있습니다.");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : items) {
            Map<String, Object> r = ref(item, label, source);
            if (r != null && out.stream().noneMatch(x -> x.get("id").equals(r.get("id")))) out.add(r);
        }
        return out.isEmpty() ? null : out;
    }

    private static List<Long> fileIds(Object v, String label, int maxFiles) {
        if (v == null) return null;
        if (!(v instanceof List<?> items)) throw bad(label + ": 형식이 올바르지 않습니다.");
        List<Long> out = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Number n) || n.longValue() <= 0 || n.doubleValue() != n.longValue()) throw bad(label + ": 첨부 번호가 올바르지 않습니다.");
            if (!out.contains(n.longValue())) out.add(n.longValue());
        }
        if (out.size() > maxFiles) throw bad(label + ": 첨부는 최대 " + maxFiles + "개입니다.");
        return out.isEmpty() ? null : out;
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
