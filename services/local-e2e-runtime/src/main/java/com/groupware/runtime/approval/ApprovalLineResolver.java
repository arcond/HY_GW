package com.groupware.runtime.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * [결재선 자동 구성기]
 * 양식의 default_steps_json(예: [{"role":"DEPT_HEAD"},{"role":"ENTITY_HEAD"}])과
 * ERP SSOT 조직 정보(erp_departments.parent_dept_id, user_dept_assignments)로 결재자를 계산한다.
 *
 * 보안 의도:
 * - 결재자는 클라이언트가 지정하지 않고 서버가 조직도에서 계산한다 (결재선 조작·자기 결재 차단).
 * - 같은 법인(활성 법인) 안에서만 결재자를 찾는다 (법인 간 결재 유출 차단).
 * - 재직(ACTIVE) + 유효기간 내 배정만 인정한다 (퇴사자·만료 겸직자에게 결재가 가지 않음).
 * - 기안자 본인은 결재자가 될 수 없고, 같은 사람이 연속으로 중복 배정되지 않는다.
 * - 결재자를 찾지 못하면 임의 기본값으로 채우지 않고 기안을 거부한다(fail-closed).
 *
 * [합의·참조]
 * - 양식 정의의 단계는 "type": "APPROVAL"(기본) 또는 "AGREEMENT"(합의)를 가질 수 있다.
 * - 기안자는 같은 법인의 재직자 중에서 합의자·참조자를 추가할 수 있다 (결재자를 빼거나 바꾸는 것은 불가).
 *   운영 그룹웨어(gw.hynux.net)와 같이 합의는 결재 뒤에 진행한다("결재 → 합의"): 추가 합의는 양식 결재선 뒤에 붙고,
 *   마지막 합의까지 끝나야 문서가 완료된다. 합의 반대는 반려로 끝나며, 남은 합의가 있으면 전결할 수 없다.
 * - 참조자는 순서 없는 열람자로, 결재·합의 권한이 없다.
 */
@Component
public class ApprovalLineResolver {

    /** 부서 계층을 따라 올라갈 최대 깊이 (순환 참조 데이터 방어) */
    private static final int MAX_DEPT_DEPTH = 20;
    private static final int MAX_STEPS = 10;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ApprovalLineResolver(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** 기안자가 추가할 수 있는 합의자·참조자 수 상한 */
    static final int MAX_AGREEMENTS = 5;
    static final int MAX_REFERENCES = 10;
    private static final String USER_ID_PATTERN = "^[A-Za-z0-9._@-]{1,64}$";

    /** 계산된 결재 단계 (순서는 1부터). stepType = APPROVAL | AGREEMENT */
    public record ResolvedStep(int stepOrder, String stepType, String role, String approverUserId, int timeoutHours) {}

    /** 최종 결재선: 순서 있는 결재·합의 단계 + 순서 없는 참조자 */
    public record ResolvedLine(List<ResolvedStep> steps, List<String> referenceUserIds, List<String> viewerUserIds) {}

    /**
     * 양식 결재선에 기안자가 고른 합의자·참조자를 더한다.
     * - 합의자·참조자는 활성 법인의 재직(유효 배정) 사용자여야 하고, 기안자 본인·이미 결재선에 있는 사람은 안 된다.
     * - 추가 합의 단계는 양식 결재선의 마지막 단계 뒤에 붙는다.
     */
    public ResolvedLine resolveWithParticipants(String companyCode, String drafterUserId, String drafterDeptId,
                                                String defaultStepsJson, Object rawAgreements, Object rawReferences,
                                                Object rawViewers) {
        List<ResolvedStep> base = resolve(companyCode, drafterUserId, drafterDeptId, defaultStepsJson);
        List<String> agreements = parseUserIds(rawAgreements, MAX_AGREEMENTS, "합의자");
        List<String> references = parseUserIds(rawReferences, MAX_REFERENCES, "참조자");
        List<String> viewers = parseUserIds(rawViewers, MAX_REFERENCES, "열람자");

        Set<String> taken = new HashSet<>();
        taken.add(drafterUserId);
        base.forEach(s -> taken.add(s.approverUserId()));
        for (String id : agreements) {
            if (!taken.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "합의자는 기안자·결재자와 겹칠 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, "합의자");
        }
        for (String id : references) {
            if (!taken.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "참조자는 기안자·결재자·합의자와 겹칠 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, "참조자");
        }
        for (String id : viewers) {
            if (!taken.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "열람자는 기안자·결재자·합의자·참조자와 겹칠 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, "열람자");
        }

        // 추가 합의 단계는 양식 결재선 뒤에 순서대로 붙인다 (운영 그룹웨어와 같은 "결재 후 합의" 순서)
        List<ResolvedStep> merged = new ArrayList<>(base);
        for (String agreementUser : agreements) {
            merged.add(new ResolvedStep(0, "AGREEMENT", "AGREEMENT", agreementUser, 24));
        }
        if (merged.size() > MAX_STEPS + MAX_AGREEMENTS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선 단계가 너무 많습니다.");
        }
        List<ResolvedStep> numbered = new ArrayList<>();
        for (int i = 0; i < merged.size(); i++) {
            ResolvedStep s = merged.get(i);
            numbered.add(new ResolvedStep(i + 1, s.stepType(), s.role(), s.approverUserId(), s.timeoutHours()));
        }
        return new ResolvedLine(numbered, references, viewers);
    }

    /** 요청의 사용자 ID 목록을 검증한다 (문자열 배열만, 중복 제거, 상한) */
    private static List<String> parseUserIds(Object raw, int max, String label) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + " 목록 형식이 올바르지 않습니다.");
        }
        Set<String> unique = new java.util.LinkedHashSet<>();
        for (Object o : list) {
            if (!(o instanceof String id) || !id.trim().matches(USER_ID_PATTERN)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + " ID가 올바르지 않습니다.");
            }
            unique.add(id.trim());
        }
        if (unique.size() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "는 최대 " + max + "명까지 지정할 수 있습니다.");
        }
        return new ArrayList<>(unique);
    }

    /** 활성 법인에 유효 배정이 있는 재직자인지 확인한다 (타 법인·퇴사자·만료 겸직 거부) */
    private void requireActiveMember(String company, String userId, String label) {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.user_id = ? AND u.account_status = 'ACTIVE' " +
            "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW())",
            Integer.class, company, userId
        );
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                label + "는 법인 " + company + "의 재직자여야 합니다: " + userId);
        }
    }

    /** 기안 화면에서 고를 수 있는 활성 법인 재직자 목록 (본인 제외) */
    public List<Map<String, Object>> listCandidates(String company, String selfUserId) {
        return jdbc.queryForList(
            "SELECT DISTINCT ON (u.user_id) u.user_id, u.full_name, a.dept_id, d.dept_name, a.position_role " +
            "FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "LEFT JOIN erp_departments d ON d.dept_id = a.dept_id AND d.company_code = a.company_code " +
            "WHERE a.company_code = ? AND u.user_id <> ? AND u.account_status = 'ACTIVE' " +
            "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
            "ORDER BY u.user_id, a.is_primary DESC",
            company, selfUserId
        );
    }

    /**
     * @param companyCode     활성 법인 (RLS 세션과 동일해야 함)
     * @param drafterUserId   기안자
     * @param drafterDeptId   기안자의 활성 법인 소속 부서 (AuthContext.activeDeptId)
     * @param defaultStepsJson 양식의 default_steps_json 원문 (null 이면 DEPT_HEAD 1단계)
     */
    public List<ResolvedStep> resolve(String companyCode, String drafterUserId, String drafterDeptId, String defaultStepsJson) {
        List<Map<String, Object>> definitions = parseDefinitions(defaultStepsJson);
        List<ResolvedStep> steps = new ArrayList<>();
        String previousApprover = null;
        for (Map<String, Object> def : definitions) {
            String role = String.valueOf(def.getOrDefault("role", "")).trim().toUpperCase(Locale.ROOT);
            if (!role.matches("^[A-Z_]{2,50}$")) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 정의가 올바르지 않습니다.");
            }
            int timeout = def.get("timeoutHours") instanceof Number n ? Math.max(1, Math.min(n.intValue(), 720)) : 24;
            String type = String.valueOf(def.getOrDefault("type", "APPROVAL")).trim().toUpperCase(Locale.ROOT);
            if (!"APPROVAL".equals(type) && !"AGREEMENT".equals(type)) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 단계 유형이 올바르지 않습니다.");
            }

            String approver = findApprover(companyCode, drafterUserId, drafterDeptId, role)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "결재선을 구성할 수 없습니다: 법인 " + companyCode + "에 '" + role + "' 결재자가 없습니다."));

            // 동일인이 연속 단계에 배정되면 한 번만 결재 (예: 부서장이 곧 법인장인 소규모 법인)
            if (approver.equals(previousApprover)) {
                continue;
            }
            steps.add(new ResolvedStep(steps.size() + 1, type, role, approver, timeout));
            previousApprover = approver;
        }
        // 결재(APPROVAL) 단계가 하나도 없으면 최종 결재권자가 없으므로 거부
        if (steps.stream().noneMatch(s -> "APPROVAL".equals(s.stepType()))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "결재선을 구성할 수 없습니다.");
        }
        return steps;
    }

    private List<Map<String, Object>> parseDefinitions(String json) {
        if (json == null || json.isBlank()) {
            return List.of(Map.of("role", "DEPT_HEAD", "timeoutHours", 24));
        }
        try {
            List<Map<String, Object>> defs = objectMapper.readValue(json, new TypeReference<>() {});
            if (defs.isEmpty() || defs.size() > MAX_STEPS) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 단계 수가 올바르지 않습니다.");
            }
            return defs;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 정의를 읽을 수 없습니다.");
        }
    }

    /**
     * 역할별 결재자 탐색 규칙
     * - 그 외 직책(DEPT_HEAD 등): 기안자 부서 → 상위 부서 순으로 올라가며 해당 직책자를 찾는다.
     *   (기안자 본인이 부서장이면 상위 부서장에게 올라간다)
     * - 계층 끝까지 DEPT_HEAD가 없으면 법인장(ENTITY_HEAD)으로 상향 결재한다.
     * - ENTITY_HEAD: 법인 전체에서 법인장을 찾는다.
     */
    private Optional<String> findApprover(String company, String drafter, String drafterDeptId, String role) {
        if (!"ENTITY_HEAD".equals(role)) {
            Optional<String> inHierarchy = findInHierarchy(company, drafter, drafterDeptId, role);
            if (inHierarchy.isPresent() || !"DEPT_HEAD".equals(role)) {
                return inHierarchy;
            }
        }
        return findCompanyWide(company, drafter, "ENTITY_HEAD");
    }

    private Optional<String> findInHierarchy(String company, String drafter, String startDeptId, String role) {
        Set<String> visited = new HashSet<>();
        String deptId = startDeptId;
        for (int depth = 0; deptId != null && depth < MAX_DEPT_DEPTH && visited.add(deptId); depth++) {
            List<String> holders = jdbc.queryForList(
                "SELECT a.user_id FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
                "WHERE a.company_code = ? AND a.dept_id = ? AND a.position_role = ? AND a.user_id <> ? " +
                "AND u.account_status = 'ACTIVE' " +
                "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
                "ORDER BY a.is_primary DESC, a.user_id ASC LIMIT 1",
                String.class, company, deptId, role, drafter
            );
            if (!holders.isEmpty()) {
                return Optional.of(holders.get(0));
            }
            // 같은 법인의 활성 상위 부서로 이동 (타 법인 부서로 넘어가지 않음)
            List<String> parents = jdbc.queryForList(
                "SELECT parent_dept_id FROM erp_departments WHERE dept_id = ? AND company_code = ? AND active_yn = TRUE",
                String.class, deptId, company
            );
            deptId = parents.isEmpty() ? null : parents.get(0);
        }
        return Optional.empty();
    }

    private Optional<String> findCompanyWide(String company, String drafter, String role) {
        List<String> holders = jdbc.queryForList(
            "SELECT a.user_id FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.position_role = ? AND a.user_id <> ? AND u.account_status = 'ACTIVE' " +
            "AND a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW()) " +
            "ORDER BY a.is_primary DESC, a.user_id ASC LIMIT 1",
            String.class, company, role, drafter
        );
        return holders.isEmpty() ? Optional.empty() : Optional.of(holders.get(0));
    }
}
