package com.groupware.runtime.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * [결재선 구성기]
 * 1) 양식 기본 결재선: default_steps_json 의 각 단계는 역할({"role":"DEPT_HEAD"}) 또는 특정인({"userId":"..."}),
 *    유형은 "type": "APPROVAL"(기본) | "AGREEMENT". 역할은 ERP 조직 계층(erp_departments.parent_dept_id,
 *    user_dept_assignments)으로 기안자마다 실제 사람으로 풀린다.
 * 2) 기안자 편집 결재선(2026-12-04 결정: 모든 양식에서 자유 편집): 기본 결재선을 불러와 조직도에서 사람을 더하고 빼고
 *    순서·유형(결재/합의)을 바꿔 상신한다. 결재·합의는 섞을 수 있고, 합의 방식이 병렬이면 이어진 합의를 동시에 진행한다.
 *
 * 서버가 지키는 것 (클라이언트가 보낸 결재선도 같은 검증을 거친다):
 * - 같은 법인(활성 법인)의 재직(ACTIVE) + 유효기간 내 배정이 있는 사람만 (타 법인·퇴사자·만료 겸직 거부).
 * - 기안자 본인은 결재선·참조·열람에 넣을 수 없고, 같은 사람을 두 번 넣을 수 없다.
 * - 결재(APPROVAL)가 1명 이상이고 마지막 줄은 결재여야 한다 (최종 결재권자 없는 문서 차단).
 * - 양식 역할을 풀 사람이 없으면 임의 기본값으로 채우지 않고 거부한다(fail-closed).
 * - 참조자는 순서 없는 수신자로 결재·합의 권한이 없고, 열람자는 최종 승인 뒤에만 본다.
 */
@Component
public class ApprovalLineResolver {

    /** 부서 계층을 따라 올라갈 최대 깊이 (순환 참조 데이터 방어) */
    private static final int MAX_DEPT_DEPTH = 20;
    private static final int MAX_STEPS = 10;
    /** 기안자가 추가할 수 있는 합의자·참조자 수 상한 */
    static final int MAX_AGREEMENTS = 5;
    static final int MAX_REFERENCES = 10;
    /** 편집 결재선 최대 인원 (결재 + 합의) */
    static final int MAX_CUSTOM_STEPS = MAX_STEPS + MAX_AGREEMENTS;
    static final String USER_ID_PATTERN = "^[A-Za-z0-9._@-]{1,64}$";
    private static final String ROLE_PATTERN = "^[A-Z_]{2,50}$";
    static final String VALID_ASSIGNMENT =
        "a.valid_from_utc <= NOW() AND (a.valid_to_utc IS NULL OR a.valid_to_utc > NOW())";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ApprovalLineResolver(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** 계산된 결재 단계 (순서는 1부터, 병렬 합의는 같은 번호). stepType = APPROVAL | AGREEMENT */
    public record ResolvedStep(int stepOrder, String stepType, String role, String approverUserId, int timeoutHours) {}

    /** 최종 결재선: 순서 있는 결재·합의 단계 + 순서 없는 참조자·열람자 + 후결자(최종 승인 뒤 확인, 결과에 영향 없음) */
    public record ResolvedLine(List<ResolvedStep> steps, List<String> referenceUserIds, List<String> viewerUserIds,
                               List<String> postApprovalUserIds) {
        public ResolvedLine(List<ResolvedStep> steps, List<String> referenceUserIds, List<String> viewerUserIds) {
            this(steps, referenceUserIds, viewerUserIds, List.of());
        }
    }

    /** 기안자가 편집한 결재선의 한 줄 (type = APPROVAL | AGREEMENT | POST_APPROVAL) */
    public record LineEntry(String type, String userId) {}

    /** 후결자 수 상한 · 부서 참조 수 상한 */
    static final int MAX_POST_APPROVALS = 3;
    static final int MAX_DEPT_REFERENCES = 5;

    // ── 기존 방식: 양식 결재선 + 추가 합의(뒤에 붙음) ─────────────────────

    /**
     * 양식 결재선에 기안자가 고른 합의자·참조자·열람자를 더한다 (결재선을 보내지 않는 기존 요청용).
     * 추가 합의 단계는 양식 결재선의 마지막 단계 뒤에 붙는다.
     */
    public ResolvedLine resolveWithParticipants(String companyCode, String drafterUserId, String drafterDeptId,
                                                String defaultStepsJson, Object rawAgreements, Object rawReferences,
                                                Object rawViewers) {
        List<ResolvedStep> base = resolve(companyCode, drafterUserId, drafterDeptId, defaultStepsJson);
        List<String> agreements = parseUserIds(rawAgreements, MAX_AGREEMENTS, "합의자");

        Set<String> taken = new HashSet<>();
        taken.add(drafterUserId);
        base.forEach(s -> taken.add(s.approverUserId()));
        for (String id : agreements) {
            if (!taken.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "합의자는 기안자·결재자와 겹칠 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, "합의자");
        }
        List<ResolvedStep> merged = new ArrayList<>(base);
        for (String agreementUser : agreements) {
            merged.add(new ResolvedStep(0, "AGREEMENT", "AGREEMENT", agreementUser, 24));
        }
        if (merged.size() > MAX_CUSTOM_STEPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선 단계가 너무 많습니다.");
        }
        List<String> references = parseUnordered(companyCode, taken, rawReferences, "참조자");
        List<String> viewers = parseUnordered(companyCode, taken, rawViewers, "열람자");
        return new ResolvedLine(number(merged, false), references, viewers);
    }

    // ── 편집 결재선 ─────────────────────────────────────────────

    /** 기안자가 조직도에서 직접 편집한 결재선을 검증하고 단계 번호를 매긴다 */
    public ResolvedLine resolveCustomLine(String companyCode, String drafterUserId, Object rawLine, Object rawMode,
                                          Object rawReferences, Object rawViewers, boolean allowTrailingAgreement) {
        List<LineEntry> entries = parseLine(companyCode, drafterUserId, rawLine, allowTrailingAgreement, true);
        boolean parallel = isParallel(rawMode);
        Set<String> taken = new HashSet<>();
        taken.add(drafterUserId);
        List<ResolvedStep> steps = new ArrayList<>();
        List<String> postApprovals = new ArrayList<>();
        for (LineEntry e : entries) {
            taken.add(e.userId());
            if ("POST_APPROVAL".equals(e.type())) {
                postApprovals.add(e.userId());
            } else {
                steps.add(new ResolvedStep(0, e.type(), e.type(), e.userId(), 24));
            }
        }
        List<String> references = parseUnordered(companyCode, taken, rawReferences, "참조자");
        List<String> viewers = parseUnordered(companyCode, taken, rawViewers, "열람자");
        return new ResolvedLine(number(steps, parallel), references, viewers, postApprovals);
    }

    /**
     * 부서 ID 목록(부서 참조·공문 수신처): 같은 법인의 활성 부서만, 중복 제거, 상한.
     * 부서원 판정은 열람 때 DB의 현재 배정으로 한다 (요청 값으로 사람을 넣지 않음).
     */
    public List<String> parseDeptIds(String companyCode, Object raw, int max, String label) {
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
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "는 최대 " + max + "개까지 지정할 수 있습니다.");
        }
        for (String deptId : unique) requireActiveDept(companyCode, deptId, label);
        return new ArrayList<>(unique);
    }

    /** 활성 법인의 활성 부서인지 확인한다 (타 법인 부서 거부) */
    public void requireActiveDept(String companyCode, String deptId, String label) {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM erp_departments WHERE dept_id = ? AND company_code = ? AND active_yn = TRUE",
            Integer.class, deptId, companyCode);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, label + "는 법인 " + companyCode + "의 활성 부서여야 합니다: " + deptId);
        }
    }

    /** 합의 방식: null·SEQUENTIAL = 순차, PARALLEL = 병렬 */
    public static boolean isParallel(Object rawMode) {
        if (rawMode == null || "SEQUENTIAL".equals(rawMode)) return false;
        if ("PARALLEL".equals(rawMode)) return true;
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "합의 방식은 SEQUENTIAL 또는 PARALLEL 입니다.");
    }

    /** 편집 결재선 검증 (나의 결재선 저장에도 같은 규칙). 순서는 요청 그대로 */
    public List<LineEntry> parseLine(String companyCode, String drafterUserId, Object rawLine) {
        return parseLine(companyCode, drafterUserId, rawLine, false, false);
    }

    /**
     * @param allowTrailingAgreement 양식 옵션: 결재선이 합의로 끝나도 된다 (예: 부서장 결재 → 총무팀 합의).
     *                               그래도 결재(APPROVAL)는 1명 이상 있어야 한다.
     * @param allowPostApproval      후결(POST_APPROVAL) 항목 허용: 결재·합의 뒤에만, 최대 3명
     */
    List<LineEntry> parseLine(String companyCode, String drafterUserId, Object rawLine,
                              boolean allowTrailingAgreement, boolean allowPostApproval) {
        if (!(rawLine instanceof List<?> list) || list.isEmpty() || list.size() > MAX_CUSTOM_STEPS + MAX_POST_APPROVALS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선은 1~" + MAX_CUSTOM_STEPS + "명이어야 합니다.");
        }
        List<LineEntry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("userId") instanceof String rawId) || !(m.get("type") instanceof String rawType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선 항목 형식이 올바르지 않습니다.");
            }
            String id = rawId.trim();
            String type = rawType.trim().toUpperCase(Locale.ROOT);
            boolean post = allowPostApproval && "POST_APPROVAL".equals(type);
            if (!id.matches(USER_ID_PATTERN) || !("APPROVAL".equals(type) || "AGREEMENT".equals(type) || post)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선 항목이 올바르지 않습니다.");
            }
            // 후결은 결재·합의가 모두 끝난 뒤에 확인하므로 결재선 맨 뒤에만 둘 수 있다
            if (!post && !entries.isEmpty() && "POST_APPROVAL".equals(entries.get(entries.size() - 1).type())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "후결자는 결재선 맨 뒤에만 둘 수 있습니다.");
            }
            if (id.equals(drafterUserId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기안자 본인은 결재선에 넣을 수 없습니다.");
            }
            if (!seen.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 사람을 결재선에 두 번 넣을 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, switch (type) { case "APPROVAL" -> "결재자"; case "AGREEMENT" -> "합의자"; default -> "후결자"; });
            entries.add(new LineEntry(type, id));
        }
        List<LineEntry> ordered = entries.stream().filter(en -> !"POST_APPROVAL".equals(en.type())).toList();
        if (entries.size() - ordered.size() > MAX_POST_APPROVALS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "후결자는 최대 " + MAX_POST_APPROVALS + "명까지 지정할 수 있습니다.");
        }
        if (ordered.size() > MAX_CUSTOM_STEPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선은 1~" + MAX_CUSTOM_STEPS + "명이어야 합니다.");
        }
        // 최종 결정은 결재자가 한다 (합의로 끝나는 결재선은 최종 결재권자가 없다) — 양식이 허용하면 합의로 끝날 수 있다
        if (ordered.stream().noneMatch(en -> "APPROVAL".equals(en.type()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선에 결재자가 한 명 이상 있어야 합니다.");
        }
        if (!allowTrailingAgreement && !"APPROVAL".equals(ordered.get(ordered.size() - 1).type())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결재선의 마지막은 결재자여야 합니다.");
        }
        return entries;
    }

    /** 단계 번호를 1부터 매긴다. parallel 이면 이어진 합의들은 같은 번호(동시 진행) */
    static List<ResolvedStep> number(List<ResolvedStep> steps, boolean parallel) {
        List<ResolvedStep> numbered = new ArrayList<>();
        int order = 0;
        String prevType = null;
        for (ResolvedStep s : steps) {
            boolean joinPrevious = parallel && "AGREEMENT".equals(s.stepType()) && "AGREEMENT".equals(prevType);
            if (!joinPrevious) order++;
            numbered.add(new ResolvedStep(order, s.stepType(), s.role(), s.approverUserId(), s.timeoutHours()));
            prevType = s.stepType();
        }
        return numbered;
    }

    // ── 참조·열람 ─────────────────────────────────────────────

    /** 참조자·열람자: 같은 법인 재직자, 이미 쓰인 사람(taken)과 겹치면 거부. 통과한 ID는 taken 에 더한다 */
    private List<String> parseUnordered(String companyCode, Set<String> taken, Object raw, String label) {
        List<String> ids = parseUserIds(raw, MAX_REFERENCES, label);
        for (String id : ids) {
            if (!taken.add(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "는 기안자·결재선·다른 참조/열람자와 겹칠 수 없습니다: " + id);
            }
            requireActiveMember(companyCode, id, label);
        }
        return ids;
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
    void requireActiveMember(String company, String userId, String label) {
        if (!isActiveMember(company, userId)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                label + "는 법인 " + company + "의 재직자여야 합니다: " + userId);
        }
    }

    private boolean isActiveMember(String company, String userId) {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.user_id = ? AND u.account_status = 'ACTIVE' AND " + VALID_ASSIGNMENT,
            Integer.class, company, userId
        );
        return n != null && n > 0;
    }

    // ── 조직도·후보 ─────────────────────────────────────────────

    /** 기안 화면에서 고를 수 있는 활성 법인 재직자 목록 (본인 제외) */
    public List<Map<String, Object>> listCandidates(String company, String selfUserId) {
        return jdbc.queryForList(
            "SELECT DISTINCT ON (u.user_id) u.user_id, u.full_name, u.position_title, a.dept_id, d.dept_name, a.position_role " +
            "FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "LEFT JOIN erp_departments d ON d.dept_id = a.dept_id AND d.company_code = a.company_code " +
            "WHERE a.company_code = ? AND u.user_id <> ? AND u.account_status = 'ACTIVE' AND " + VALID_ASSIGNMENT + " " +
            "ORDER BY u.user_id, a.is_primary DESC",
            company, selfUserId
        );
    }

    /**
     * 결재 정보 창의 조직도: 활성 법인의 활성 부서(상위 부서 포함)와 재직자(본인 포함, 화면에서 선택만 막는다).
     * 사람은 유효 배정마다 한 번씩(겸직이면 여러 부서에) 나온다.
     */
    public Map<String, Object> listOrg(String company) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("departments", jdbc.queryForList(
            "SELECT dept_id, dept_name, parent_dept_id FROM erp_departments WHERE company_code = ? AND active_yn = TRUE " +
            "ORDER BY dept_name, dept_id", company));
        out.put("members", jdbc.queryForList(
            "SELECT a.dept_id, u.user_id, u.full_name, u.position_title, bool_or(a.is_primary) AS is_primary " +
            "FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "JOIN erp_departments d ON d.dept_id = a.dept_id AND d.company_code = a.company_code AND d.active_yn = TRUE " +
            "WHERE a.company_code = ? AND u.account_status = 'ACTIVE' AND " + VALID_ASSIGNMENT + " " +
            "GROUP BY a.dept_id, u.user_id, u.full_name, u.position_title ORDER BY u.full_name, u.user_id", company));
        return out;
    }

    // ── 양식 기본 결재선 ─────────────────────────────────────────

    /**
     * 관리자가 저장하는 양식 기본 결재선을 검증·정규화한다.
     * 항목: {"type":"APPROVAL|AGREEMENT", "role":"DEPT_HEAD"} 또는 {"type":..., "userId":"..."} (+ timeoutHours).
     * 특정인은 법인 양식에서만 (전사 공통 ALL 양식은 법인마다 사람이 달라 역할만), 그 법인 재직자여야 한다.
     */
    public List<Map<String, Object>> normalizeTemplateSteps(String formCompany, Object raw) {
        if (raw == null) {
            return List.of(Map.of("type", "APPROVAL", "role", "DEPT_HEAD", "timeoutHours", 24));
        }
        if (!(raw instanceof List<?> list) || list.isEmpty() || list.size() > MAX_STEPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기본 결재선은 1~" + MAX_STEPS + "단계여야 합니다.");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기본 결재선 항목 형식이 올바르지 않습니다.");
            }
            String type = String.valueOf(m.get("type") == null ? "APPROVAL" : m.get("type")).trim().toUpperCase(Locale.ROOT);
            if (!"APPROVAL".equals(type) && !"AGREEMENT".equals(type)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "단계 유형은 APPROVAL 또는 AGREEMENT 입니다.");
            }
            int timeout = m.get("timeoutHours") instanceof Number n ? Math.max(1, Math.min(n.intValue(), 720)) : 24;
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("type", type);
            if (m.get("userId") instanceof String uid && m.get("role") == null) {
                String id = uid.trim();
                if (!id.matches(USER_ID_PATTERN)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기본 결재자 ID가 올바르지 않습니다.");
                }
                if ("ALL".equals(formCompany)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "전사 공통 양식에는 특정인을 지정할 수 없습니다 (역할만).");
                }
                requireActiveMember(formCompany, id, "기본 결재자");
                step.put("userId", id);
            } else if (m.get("role") instanceof String r && m.get("userId") == null && r.trim().toUpperCase(Locale.ROOT).matches(ROLE_PATTERN)) {
                step.put("role", r.trim().toUpperCase(Locale.ROOT));
            } else {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "각 단계는 역할(role) 또는 특정인(userId) 중 하나여야 합니다.");
            }
            step.put("timeoutHours", timeout);
            out.add(step);
        }
        if (out.stream().noneMatch(s -> "APPROVAL".equals(s.get("type")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기본 결재선에 결재 단계가 하나 이상 있어야 합니다.");
        }
        return out;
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
            int timeout = def.get("timeoutHours") instanceof Number n ? Math.max(1, Math.min(n.intValue(), 720)) : 24;
            String type = String.valueOf(def.getOrDefault("type", "APPROVAL")).trim().toUpperCase(Locale.ROOT);
            if (!"APPROVAL".equals(type) && !"AGREEMENT".equals(type)) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 단계 유형이 올바르지 않습니다.");
            }

            String role;
            String approver;
            if (def.get("userId") instanceof String uid && def.get("role") == null) {
                // 특정인 단계: 기안자 본인이면 건너뛴다(자기 결재 불가), 재직자가 아니면 거부(fail-closed)
                role = "USER";
                approver = uid.trim();
                if (approver.equals(drafterUserId)) continue;
                if (!approver.matches(USER_ID_PATTERN) || !isActiveMember(companyCode, approver)) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "결재선을 구성할 수 없습니다: 양식에 지정된 결재자(" + approver + ")가 법인 " + companyCode + "의 재직자가 아닙니다.");
                }
            } else {
                role = String.valueOf(def.getOrDefault("role", "")).trim().toUpperCase(Locale.ROOT);
                if (!role.matches(ROLE_PATTERN)) {
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "양식 결재선 정의가 올바르지 않습니다.");
                }
                String r = role;
                Optional<String> mappedDept = mappedDept(companyCode, role);
                if (mappedDept.isPresent()) {
                    // 부서 매핑 역할(예: GA_TEAM 총무팀): 기안자 계층과 무관하게 매핑된 부서의 부서장
                    approver = deptHead(companyCode, mappedDept.get())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "결재선을 구성할 수 없습니다: '" + r + "' 부서에 부서장이 없습니다."));
                    if (approver.equals(drafterUserId)) continue; // 기안자 본인이 그 부서장이면 자기 결재 불가 → 건너뜀
                } else {
                    approver = findApprover(companyCode, drafterUserId, drafterDeptId, role)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "결재선을 구성할 수 없습니다: 법인 " + companyCode + "에 '" + r + "' 결재자가 없습니다."));
                }
            }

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
                "AND u.account_status = 'ACTIVE' AND " + VALID_ASSIGNMENT + " " +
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

    /**
     * 양식 필드 권한(permissions.role)의 역할 판정용: 문서 기준으로 그 역할을 맡는 사람 (resolve 와 같은 규칙).
     * 부서 매핑 역할은 매핑 부서의 부서장, 그 외는 기안 부서 계층(법인장은 법인 전체). 못 찾으면 비어 있다.
     */
    Optional<String> approverForRole(String company, String drafter, String drafterDeptId, String role) {
        Optional<String> dept = mappedDept(company, role);
        return dept.isPresent() ? deptHead(company, dept.get()) : findApprover(company, drafter, drafterDeptId, role);
    }

    /** 법인별 역할 → 부서 매핑 (approval_role_depts, 관리자가 지정). 활성 부서만 */
    private Optional<String> mappedDept(String company, String role) {
        List<String> depts = jdbc.queryForList(
            "SELECT r.dept_id FROM approval_role_depts r JOIN erp_departments d ON d.dept_id = r.dept_id AND d.company_code = r.company_code " +
            "WHERE r.company_code = ? AND r.role_code = ? AND d.active_yn = TRUE",
            String.class, company, role);
        return depts.isEmpty() ? Optional.empty() : Optional.of(depts.get(0));
    }

    /** 부서의 재직 부서장 (기안자 본인일 수 있다 — 호출자가 판단) */
    private Optional<String> deptHead(String company, String deptId) {
        List<String> heads = jdbc.queryForList(
            "SELECT a.user_id FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.dept_id = ? AND a.position_role = 'DEPT_HEAD' AND u.account_status = 'ACTIVE' " +
            "AND " + VALID_ASSIGNMENT + " ORDER BY a.is_primary DESC, a.user_id ASC LIMIT 1",
            String.class, company, deptId);
        return heads.isEmpty() ? Optional.empty() : Optional.of(heads.get(0));
    }

    private Optional<String> findCompanyWide(String company, String drafter, String role) {
        List<String> holders = jdbc.queryForList(
            "SELECT a.user_id FROM user_dept_assignments a JOIN erp_users u ON u.user_id = a.user_id " +
            "WHERE a.company_code = ? AND a.position_role = ? AND a.user_id <> ? AND u.account_status = 'ACTIVE' " +
            "AND " + VALID_ASSIGNMENT + " ORDER BY a.is_primary DESC, a.user_id ASC LIMIT 1",
            String.class, company, role, drafter
        );
        return holders.isEmpty() ? Optional.empty() : Optional.of(holders.get(0));
    }
}
