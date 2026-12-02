-- =============================================================================
-- [4계층] 로컬 E2E 실행용 초기 시드 데이터 (PostgreSQL 영구 저장 확인용)
-- - 멱등성(ON CONFLICT DO NOTHING) 보장
-- =============================================================================

INSERT INTO erp_departments (dept_id, company_code, dept_name) VALUES
    ('DEPT-KR-IT', 'KR', '글로벌IT팀'),
    ('DEPT-KR-HR', 'KR', '인사팀'),
    ('DEPT-VN-OPS', 'VN', '베트남 생산관리팀'),
    ('DEPT-CN-OPS', 'CN', '중국 법인 운영팀'),
    ('DEPT-ID-OPS', 'ID', '인도네시아 법인 운영팀')
ON CONFLICT DO NOTHING;

INSERT INTO erp_users (user_id, erp_emp_no, primary_company, full_name, work_email, employment_type, account_status, preferred_tz) VALUES
    ('admin.kr', 'ERP-2020001', 'KR', '김관리자 (겸직)', 'admin.kr@company.local', 'REGULAR', 'ACTIVE', 'Asia/Seoul'),
    ('ceo.kr',   'ERP-2015001', 'KR', '이대표', 'ceo.kr@company.local', 'REGULAR', 'ACTIVE', 'Asia/Seoul'),
    ('staff.kr', 'ERP-2023001', 'KR', '박사원', 'staff.kr@company.local', 'REGULAR', 'ACTIVE', 'Asia/Seoul'),
    ('staff.vn', 'ERP-VN23001', 'VN', 'Nguyen Staff', 'staff.vn@company.local', 'REGULAR', 'ACTIVE', 'Asia/Ho_Chi_Minh')
ON CONFLICT DO NOTHING;

-- 겸직/직책 배정 (권한의 원천: 법인 접근·부서·직책 역할은 이 테이블에서 계산된다)
INSERT INTO user_dept_assignments (user_id, company_code, dept_id, position_role, is_primary) VALUES
    ('admin.kr', 'KR', 'DEPT-KR-IT',  'DEPT_HEAD',   TRUE),
    ('admin.kr', 'VN', 'DEPT-VN-OPS', 'DEPT_HEAD',   FALSE),
    ('admin.kr', 'CN', 'DEPT-CN-OPS', 'DEPT_HEAD',   FALSE),
    ('admin.kr', 'ID', 'DEPT-ID-OPS', 'DEPT_HEAD',   FALSE),
    ('ceo.kr',   'KR', 'DEPT-KR-HR',  'ENTITY_HEAD', TRUE),
    ('staff.kr', 'KR', 'DEPT-KR-IT',  'EMPLOYEE',    TRUE),
    ('staff.vn', 'VN', 'DEPT-VN-OPS', 'EMPLOYEE',    TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO approval_form_categories (category_id, company_code, category_code, category_name, sort_order) VALUES
    (1, 'ALL', 'GENERAL', '공통/인사/재무', 1)
ON CONFLICT DO NOTHING;
SELECT setval(pg_get_serial_sequence('approval_form_categories', 'category_id'), GREATEST((SELECT COALESCE(MAX(category_id), 1) FROM approval_form_categories), 1));

INSERT INTO approval_form_templates (category_id, company_code, form_code, form_name, workflow_type, schema_json, default_steps_json, min_security_level, created_by) VALUES
    (1, 'ALL', 'LEAVE_REQ', '휴가 신청서', 'FAST_TRACK', '{"fields":["title","content"]}', '[{"role":"DEPT_HEAD","timeoutHours":12}]', 'INTERNAL', 'SYSTEM'),
    (1, 'KR',  'CAPEX_APPROVAL', '설비투자 품의서', 'CRITICAL', '{"fields":["title","content"]}', '[{"role":"DEPT_HEAD","timeoutHours":24},{"role":"ENTITY_HEAD","timeoutHours":48}]', 'CONFIDENTIAL', 'SYSTEM'),
    (1, 'VN',  'VN_EXPENSE', '베트남 법인 경비 지출결의서', 'STANDARD', '{"fields":["title","content"]}', '[{"role":"ENTITY_HEAD","timeoutHours":24}]', 'INTERNAL', 'SYSTEM')
ON CONFLICT DO NOTHING;

INSERT INTO board_masters (company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt, created_by) VALUES
    ('ALL', 'NOTICE_ALL', '전사 공지사항', '한국 본사 및 전 해외 법인 공통 필독 공지', FALSE, TRUE, TRUE, 'SYSTEM'),
    ('KR',  'KR_GENERAL', '한국 본사 업무 공유', '한국 본사 임직원 전용 게시판 (타 법인 격리)', TRUE, TRUE, FALSE, 'SYSTEM'),
    ('VN',  'VN_NOTICE',  '베트남 법인 공지/HR', '베트남 법인 전용 공지 및 인사 문의', TRUE, TRUE, TRUE, 'SYSTEM'),
    ('CN',  'CN_NOTICE',  '중국 법인 로컬 공지', '중국 법인 전용 공지 (PIPL 준수)', TRUE, TRUE, TRUE, 'SYSTEM'),
    ('ID',  'ID_NOTICE',  '인도네시아 법인 공지', '인도네시아 법인 전용 공지', TRUE, TRUE, TRUE, 'SYSTEM')
ON CONFLICT DO NOTHING;
