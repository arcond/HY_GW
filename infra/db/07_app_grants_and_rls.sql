-- =============================================================================
-- [4계층] 앱 계정 권한 최소화 + 전 테넌트 테이블 FORCE RLS
-- - 앱 계정(gw_app)은 필요한 DML만 보유. 감사로그·결재이력은 INSERT/SELECT만 (변경·삭제 불가).
-- - ERP 디렉터리(erp_users 등)는 읽기 전용. 개인정보 분리 스키마(pii_*)는 권한 없음.
-- - 모든 정책은 USING + WITH CHECK를 함께 두어 조회와 쓰기 모두 법인 격리한다.
-- - 전사 공통(ALL) 행은 누구나 조회 가능, 쓰기는 앱이 app.allow_global_write='on'으로 표시한
--   트랜잭션(SYSTEM_ADMIN)에서만 허용한다.
-- - 세션 변수가 없으면(NULL) 어떤 행도 보이지 않는다 (fail-closed).
-- =============================================================================

CREATE OR REPLACE FUNCTION gw_current_company() RETURNS text
LANGUAGE sql STABLE AS $$
  SELECT NULLIF(current_setting('app.current_company_code', true), '')
$$;

CREATE OR REPLACE FUNCTION gw_global_write_allowed() RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(current_setting('app.allow_global_write', true), '') = 'on'
$$;

GRANT USAGE ON SCHEMA public TO gw_app;
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM gw_app;

-- ERP SSOT 디렉터리: 읽기 전용 (동기화 배치는 별도 계정으로 쓰기)
GRANT SELECT ON companies, erp_users, erp_departments, user_dept_assignments TO gw_app;

-- 업무 데이터
GRANT SELECT, INSERT, UPDATE ON
  approval_form_categories, approval_form_templates, approval_agencies,
  approval_documents, approval_line_steps, user_signatures,
  board_masters, board_posts, board_comments, board_attachments,
  event_outbox
TO gw_app;

-- 추가 전용(append-only) 테이블
GRANT SELECT, INSERT ON approval_histories, central_audit_logs, board_read_receipts TO gw_app;

GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO gw_app;

DO $$
DECLARE
  t text;
  tenant_only text[] := ARRAY[
    'approval_agencies', 'approval_documents', 'approval_line_steps', 'approval_histories',
    'user_signatures', 'board_comments', 'board_read_receipts', 'event_outbox', 'central_audit_logs'
  ];
  shared_global text[] := ARRAY[
    'approval_form_categories', 'approval_form_templates', 'board_masters', 'board_posts', 'board_attachments'
  ];
BEGIN
  FOREACH t IN ARRAY tenant_only LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('DROP POLICY IF EXISTS %I ON %I', 'tenant_rls_' || t, t);
    EXECUTE format(
      'CREATE POLICY %I ON %I USING (company_code = gw_current_company()) ' ||
      'WITH CHECK (company_code = gw_current_company())',
      'tenant_rls_' || t, t);
  END LOOP;

  FOREACH t IN ARRAY shared_global LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('DROP POLICY IF EXISTS %I ON %I', 'tenant_rls_' || t, t);
    EXECUTE format(
      'CREATE POLICY %I ON %I USING (company_code = ''ALL'' OR company_code = gw_current_company()) ' ||
      'WITH CHECK (company_code = gw_current_company() OR (company_code = ''ALL'' AND gw_global_write_allowed()))',
      'tenant_rls_' || t, t);
  END LOOP;
END
$$;
