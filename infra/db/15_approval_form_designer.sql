-- =============================================================================
-- [4계층] 결재 양식 디자이너 + 기본 양식 4종 (명함신청서, 연구소 ISO, 문서등록, 비자발급 신청)
-- - schema_json 필드 유형 추가: richtext(서식 있는 글, 서버가 HTML 정리), grid(표), cascade(연결 목록)
--   공통 키: key, label, type, required, inline(연속된 inline 항목은 한 줄 표로 표시)
-- - 분류 GA(총무)·RND(연구소) 추가. 출장은 기존 TRAVEL 을 쓴다.
-- 멱등: 재실행 가능 (분류·양식은 코드 기준으로 갱신).
-- =============================================================================
INSERT INTO approval_form_categories (company_code, category_code, category_name, sort_order) VALUES
    ('ALL', 'GA', '총무', 4),
    ('ALL', 'RND', '연구소', 5)
ON CONFLICT (company_code, category_code) DO UPDATE SET category_name = EXCLUDED.category_name, sort_order = EXCLUDED.sort_order;

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by)
SELECT c.category_id, 'ALL', 'BIZCARD_REQ', '명함신청서', 'STANDARD', $json${
  "fields": [
    {
      "key": "card",
      "label": "명함 내용",
      "type": "grid",
      "required": true,
      "rows": [
        "이름",
        "부서",
        "직급",
        "TEL",
        "FAX",
        "주소",
        "E-Mail",
        "C.P"
      ],
      "columns": [
        "한글",
        "영문"
      ]
    }
  ]
}$json$::jsonb, '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb, 'INTERNAL', 'SYSTEM'
FROM approval_form_categories c WHERE c.company_code = 'ALL' AND c.category_code = 'GA'
ON CONFLICT (company_code, form_code) DO UPDATE SET category_id = EXCLUDED.category_id, form_name = EXCLUDED.form_name, schema_json = EXCLUDED.schema_json;

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by)
SELECT c.category_id, 'ALL', 'RND_ISO', '연구소 ISO', 'STANDARD', $json${
  "fields": [
    {
      "key": "body",
      "label": "내용",
      "type": "richtext",
      "required": true
    }
  ]
}$json$::jsonb, '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb, 'INTERNAL', 'SYSTEM'
FROM approval_form_categories c WHERE c.company_code = 'ALL' AND c.category_code = 'RND'
ON CONFLICT (company_code, form_code) DO UPDATE SET category_id = EXCLUDED.category_id, form_name = EXCLUDED.form_name, schema_json = EXCLUDED.schema_json;

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by)
SELECT c.category_id, 'ALL', 'DOC_REGISTER', '문서등록', 'STANDARD', $json${
  "fields": [
    {
      "key": "product",
      "label": "제품분류",
      "type": "cascade",
      "inline": true,
      "levels": [
        "제품분류1",
        "제품분류2",
        "제품분류3"
      ],
      "tree": [
        {
          "label": "제어계측",
          "children": [
            {
              "label": "온도조절계",
              "children": [
                {
                  "label": "TH500 SERIES"
                }
              ]
            }
          ]
        }
      ]
    },
    {
      "key": "fileType",
      "label": "파일종류",
      "type": "select",
      "inline": true,
      "options": [
        "회로도",
        "부품도",
        "조립도",
        "사양서",
        "기타"
      ]
    },
    {
      "key": "docGrade",
      "label": "보안등급",
      "type": "select",
      "inline": true,
      "options": [
        "1등급",
        "2등급",
        "3등급"
      ]
    },
    {
      "key": "devPeriod",
      "label": "개발기간",
      "type": "dateRange"
    },
    {
      "key": "request",
      "label": "요청내용",
      "type": "richtext",
      "required": true
    }
  ]
}$json$::jsonb, '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb, 'INTERNAL', 'SYSTEM'
FROM approval_form_categories c WHERE c.company_code = 'ALL' AND c.category_code = 'RND'
ON CONFLICT (company_code, form_code) DO UPDATE SET category_id = EXCLUDED.category_id, form_name = EXCLUDED.form_name, schema_json = EXCLUDED.schema_json;

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by)
SELECT c.category_id, 'ALL', 'VISA_REQ', '비자발급 신청', 'STANDARD', $json${
  "fields": [
    {
      "key": "visaName",
      "label": "비자명",
      "type": "text",
      "required": true
    },
    {
      "key": "reason",
      "label": "발급요청 사유",
      "type": "textarea",
      "required": true
    }
  ]
}$json$::jsonb, '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb, 'INTERNAL', 'SYSTEM'
FROM approval_form_categories c WHERE c.company_code = 'ALL' AND c.category_code = 'TRAVEL'
ON CONFLICT (company_code, form_code) DO UPDATE SET category_id = EXCLUDED.category_id, form_name = EXCLUDED.form_name, schema_json = EXCLUDED.schema_json;
