package com.groupware.runtime.approval;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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
}
