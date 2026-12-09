package com.groupware.runtime.approval.migration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * [S04] v1(평면 fields) 양식 정의 → schemaVersion 2.
 * fields 는 그대로 두고, 1열 구역에 한 줄씩 배치한다 (구역당 100줄 한도라 100개마다 구역을 나눈다).
 * 옛 문서의 fieldDefs 스냅샷은 건드리지 않는다. 결과는 호출자가 검증한 뒤 DRAFT 버전으로만 저장한다.
 */
public final class LegacySchemaUpgrader {

    /** schema 가 null 이면 skipReason 에 건너뛴 이유 */
    public record Result(ObjectNode schema, String skipReason) {}

    private LegacySchemaUpgrader() {}

    public static Result upgrade(JsonNode schema) {
        if (schema == null || !schema.isObject()) return new Result(null, "양식 정의를 읽을 수 없습니다.");
        if (schema.path("schemaVersion").asInt(1) == 2) return new Result(null, "이미 v2 양식입니다.");
        JsonNode fields = schema.path("fields");
        boolean structured = fields.isArray() && !fields.isEmpty();
        for (JsonNode f : fields) if (!f.isObject()) structured = false;
        // 옛 자유 양식 {"fields":["title","content"]} 이나 항목 없는 양식은 본문 입력이라 배치할 항목이 없다
        if (!structured) return new Result(null, "본문 입력 양식이라 변환할 항목이 없습니다.");

        ObjectNode out = ((ObjectNode) schema).deepCopy();
        out.put("schemaVersion", 2);
        ObjectNode layout = out.putObject("layout");
        layout.put("paper", "A4");
        ArrayNode sections = layout.putArray("sections");
        ArrayNode rows = null;
        for (int i = 0; i < fields.size(); i++) {
            if (i % 100 == 0) {
                ObjectNode sec = sections.addObject();
                sec.put("columns", 1);
                rows = sec.putArray("rows");
            }
            rows.addArray().addObject().put("field", fields.get(i).path("key").asText()).put("span", 1);
        }
        return new Result(out, null);
    }
}
