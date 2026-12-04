package com.groupware.runtime.approval;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 구조화 양식(schema_json.fields 가 객체 배열)의 입력값 검증·정규화·요약.
 * - 클라이언트가 보낸 값은 양식에 정의된 키만, 유형에 맞게 받는다 (모르는 키·형식 오류는 400).
 * - 필수 여부는 상신 때만 본다 (임시 저장은 일부만 채워도 된다).
 * - dateRange 의 사용일수는 서버가 계산한다 (클라이언트 값은 무시).
 */
final class ApprovalFormFields {

    private static final int TEXT_MAX = 200;
    private static final int TEXTAREA_MAX = 4000;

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
                default -> putText(out, key, text(v, label, TEXT_MAX));
            }
            if (requireAll && d.path("required").asBoolean(false) && !out.containsKey(key)) {
                throw bad(label + "을(를) 입력하세요.");
            }
        }
        return out;
    }

    /** 메일·PDF 용 한 줄씩 요약: "휴가 종류: 연차" */
    static String summary(List<JsonNode> defs, Map<String, Object> values) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode d : defs) {
            Object v = values.get(d.path("key").asText());
            if (v == null) continue;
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
