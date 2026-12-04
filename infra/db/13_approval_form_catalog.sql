-- =============================================================================
-- [4계층] 결재 양식 분류 + 구조화 입력 양식 (운영 그룹웨어의 "결재양식 선택" 화면을 따른다)
-- - 분류(인사·출장·근태·일반)를 두고 양식 선택 창에서 분류 트리로 보여 준다.
-- - schema_json 의 fields 가 객체 배열이면 구조화 양식이다 (서버가 값 검증·사용일수 계산).
--   옛 양식의 {"fields":["title","content"]} 는 자유 양식(본문 입력) 그대로다.
--   필드 유형: text, textarea, select(options), dateRange(countDays: 평일 수, halfDayField/halfDayOptions: 반차 0.5일)
-- - retentionYears: 보존연한(년), notes: 양식 아래 안내문.
-- 멱등: 재실행 가능 (분류·양식은 코드 기준으로 갱신).
-- =============================================================================
UPDATE approval_form_categories SET category_name = '일반', sort_order = 9 WHERE category_id = 1;

INSERT INTO approval_form_categories (company_code, category_code, category_name, sort_order) VALUES
    ('ALL', 'HR', '인사', 1),
    ('ALL', 'TRAVEL', '출장', 2),
    ('ALL', 'ATTENDANCE', '근태', 3)
ON CONFLICT (company_code, category_code) DO UPDATE SET category_name = EXCLUDED.category_name, sort_order = EXCLUDED.sort_order;

-- 옛 "휴가 신청서"(LEAVE_REQ)는 본문만 있는 자유 양식이라 "일반 기안"으로 이름을 바꾸고, 구조화된 휴가신청서를 따로 둔다
UPDATE approval_form_templates SET form_name = '일반 기안' WHERE company_code = 'ALL' AND form_code = 'LEAVE_REQ';

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by)
SELECT c.category_id, 'ALL', 'LEAVE_FORM', '휴가신청서', 'FAST_TRACK', $json${
  "retentionYears": 10,
  "fields": [
    {"key": "leaveType", "label": "휴가 종류", "type": "select", "required": true,
     "options": ["연차", "오전 반차", "오후 반차", "경조 휴가", "예비군·민방위", "병가", "기타"]},
    {"key": "period", "label": "휴가 기간", "type": "dateRange", "required": true, "countDays": true,
     "halfDayField": "leaveType", "halfDayOptions": ["오전 반차", "오후 반차"]},
    {"key": "reason", "label": "휴가 사유", "type": "textarea", "required": true}
  ],
  "notes": [
    "[당일 반차 신청시] 시작일만 입력 (사용일수 0.5일)",
    "[예비군/민방위 신청시] 통지서 스캔하여 파일 첨부",
    "[경조휴가 신청시] 증빙서류 스캔하여 파일 첨부 (예: 청첩장 등본 등)"
  ]
}$json$::jsonb, '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb, 'INTERNAL', 'SYSTEM'
FROM approval_form_categories c WHERE c.company_code = 'ALL' AND c.category_code = 'ATTENDANCE'
ON CONFLICT (company_code, form_code) DO UPDATE SET category_id = EXCLUDED.category_id, schema_json = EXCLUDED.schema_json;
