package com.groupware.runtime.approval;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 양식 단계별 필드 권한 판정 (schema/payload 의 permissions, 계약 field_schema.json permissionRule).
 * - 규칙이 없으면 기안(DRAFT)은 editable, 그 외 단계는 readonly.
 * - 한 단계에 맞는 규칙이 여럿이면: 역할(role)을 지정한 규칙이 일반 규칙보다 우선하고, 같은 급끼리는 가장 좁은 권한.
 * - 사용자가 문서에서 여러 단계를 맡으면(예: 결재자이면서 참조자) 보기 권한은 그중 가장 넓은 것.
 * - 역할은 문서(기안자·기안 부서) 기준으로 서버가 푼 담당자와 그 단계 담당자가 같은지로만 본다 (요청 값을 믿지 않음).
 *   역할을 풀 수 없으면 그 규칙은 맞지 않는 것으로 본다 (fail-closed: 기본 권한).
 */
final class ApprovalFormAccess {

    static final String EDITABLE = "editable";
    static final String READONLY = "readonly";
    static final String HIDDEN = "hidden";
    private static final List<String> NARROW_TO_WIDE = List.of(HIDDEN, READONLY, EDITABLE);

    /** 문서에서 맡은 한 단계. names 예: {"AGREEMENT","STEP:2"}, userId 는 그 단계의 지정 담당자(대결이면 위임자) */
    record Stage(Set<String> names, String userId) {
        static final Stage VIEWER = new Stage(Set.of("VIEWER"), null);

        static Stage draft(String drafterUserId) {
            return new Stage(Set.of("DRAFT"), drafterUserId);
        }

        /** 결재선 행의 단계 이름. 부서 참조는 참조, 후결은 계약에 단계가 없어 기본 권한(readonly) */
        static Stage ofStep(String stepType, int stepOrder, String userId) {
            return switch (stepType) {
                case "APPROVAL", "AGREEMENT" -> new Stage(Set.of(stepType, "STEP:" + stepOrder), userId);
                case "DEPT_REFERENCE" -> new Stage(Set.of("REFERENCE"), userId);
                default -> new Stage(Set.of(stepType), userId);
            };
        }
    }

    private ApprovalFormAccess() {}

    /**
     * 한 단계에서 필드의 권한.
     * @param roleHolder 역할 코드 → 이 문서에서 그 역할을 맡는 사용자 ID (없으면 null)
     */
    static String access(JsonNode permissions, String fieldKey, Stage stage, Function<String, String> roleHolder) {
        String byRole = null;
        String plain = null;
        for (JsonNode r : permissions) {
            if (!stage.names().contains(r.path("stage").asText())) continue;
            boolean hit = false;
            for (JsonNode f : r.path("fields")) hit |= fieldKey.equals(f.asText());
            if (!hit) continue;
            String a = r.path("access").asText(READONLY);
            if (r.hasNonNull("role")) {
                String holder = stage.userId() == null ? null : roleHolder.apply(r.get("role").asText());
                if (holder != null && holder.equals(stage.userId())) byRole = narrower(byRole, a);
            } else {
                plain = narrower(plain, a);
            }
        }
        if (byRole != null) return byRole;
        if (plain != null) return plain;
        return stage.names().contains("DRAFT") ? EDITABLE : READONLY;
    }

    /** 보기 권한: 맡은 단계 중 가장 넓은 것. 맡은 단계가 없으면(부서 열람 등) 열람자(VIEWER)로 본다 */
    static String viewAccess(JsonNode permissions, String fieldKey, List<Stage> stages, Function<String, String> roleHolder) {
        String best = null;
        for (Stage s : stages.isEmpty() ? List.of(Stage.VIEWER) : stages) {
            String a = access(permissions, fieldKey, s, roleHolder);
            if (best == null || NARROW_TO_WIDE.indexOf(a) > NARROW_TO_WIDE.indexOf(best)) best = a;
        }
        return best;
    }

    /** 어느 단계에서든 숨김 규칙이 있는 필드 (메일처럼 받는 사람 단계를 가리기 어려운 곳에서 빼는 용도) */
    static boolean hiddenSomewhere(JsonNode permissions, String fieldKey) {
        for (JsonNode r : permissions) {
            if (!HIDDEN.equals(r.path("access").asText())) continue;
            for (JsonNode f : r.path("fields")) if (fieldKey.equals(f.asText())) return true;
        }
        return false;
    }

    private static String narrower(String current, String next) {
        if (!NARROW_TO_WIDE.contains(next)) next = HIDDEN; // 알 수 없는 값은 가장 좁게
        return current == null || NARROW_TO_WIDE.indexOf(next) < NARROW_TO_WIDE.indexOf(current) ? next : current;
    }
}
