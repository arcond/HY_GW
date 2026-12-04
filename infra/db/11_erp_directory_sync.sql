-- =============================================================================
-- [4계층] ERP 직원·부서 동기화 (읽기 전용 ERP → 그룹웨어 erp_* 테이블)
-- - 호출: 소유자 계정(gw_owner)으로 SELECT gw_sync_erp_directory(<스냅샷 jsonb>);
--   스냅샷은 deploy/hytest/erp-sync/erp_directory_export.py 가 만든다. gw_app 은 실행 권한도 쓰기 권한도 없다.
-- - 동기화가 관리하는 행은 sync_source = 'ERP' 인 행뿐이다. 시드·데모 사용자(admin.kr 등)와 그 배정은 건드리지 않는다.
-- - 부서장·대표 역할은 스냅샷의 자동 규칙(직위)에 erp_role_overrides 의 수동 보정을 더하고 뺀 결과다.
-- - 사람·배정은 지우지 않는다: 스냅샷에서 빠진 사람은 RETIRED, 빠진 배정은 valid_to_utc 로 끝낸다 (결재 이력 보존).
-- 멱등: 재실행 가능.
-- =============================================================================
ALTER TABLE erp_users       ADD COLUMN IF NOT EXISTS sync_source VARCHAR(10);
ALTER TABLE erp_departments ADD COLUMN IF NOT EXISTS sync_source VARCHAR(10);
-- 화면 표시용 직위명(예: 부장). 권한 판단에는 쓰지 않는다 (권한은 user_dept_assignments.position_role).
ALTER TABLE erp_users       ADD COLUMN IF NOT EXISTS position_title VARCHAR(50);

-- 수동 보정: ADD 는 자동 규칙에 없는 역할을 주고, REMOVE 는 자동 규칙이 준 역할을 뺀다. 다음 동기화에도 유지된다.
CREATE TABLE IF NOT EXISTS erp_role_overrides (
    user_id       VARCHAR(64) NOT NULL REFERENCES erp_users(user_id),
    company_code  VARCHAR(10) NOT NULL REFERENCES companies(company_code),
    dept_id       VARCHAR(64) NOT NULL REFERENCES erp_departments(dept_id),
    position_role VARCHAR(50) NOT NULL,
    action        VARCHAR(10) NOT NULL CHECK (action IN ('ADD', 'REMOVE')),
    note          VARCHAR(200),
    created_utc   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, company_code, dept_id, position_role)
);

CREATE OR REPLACE FUNCTION gw_sync_erp_directory(p jsonb, min_keep numeric DEFAULT 0.7)
RETURNS jsonb LANGUAGE plpgsql AS $$
DECLARE
    co           text := p->>'company';
    n_users      int  := COALESCE(jsonb_array_length(p->'users'), 0);
    n_depts      int  := COALESCE(jsonb_array_length(p->'departments'), 0);
    prev_active  int;
    n_dept_off   int;
    n_retired    int;
    n_assign_up  int;
    n_assign_end int;
BEGIN
    IF co IS NULL OR NOT EXISTS (SELECT 1 FROM companies WHERE company_code = co) THEN
        RAISE EXCEPTION 'ERP 동기화: 알 수 없는 법인 %', co;
    END IF;
    IF n_users = 0 OR n_depts = 0 THEN
        RAISE EXCEPTION 'ERP 동기화: 빈 스냅샷 (직원 %, 부서 %)', n_users, n_depts;
    END IF;
    -- ERP 조회가 일부만 성공해 대량 퇴직 처리되는 것을 막는다
    SELECT count(*) INTO prev_active FROM erp_users
     WHERE sync_source = 'ERP' AND primary_company = co AND account_status = 'ACTIVE';
    IF n_users < prev_active * min_keep THEN
        RAISE EXCEPTION 'ERP 동기화: 재직자 급감 % → % (기준 %), 중단', prev_active, n_users, min_keep;
    END IF;
    -- 시드·수동 행과 ID가 겹치면 덮어쓰지 않고 멈춘다
    IF EXISTS (SELECT 1 FROM jsonb_array_elements(p->'users') u JOIN erp_users t ON t.user_id = u->>'id'
                WHERE t.sync_source IS DISTINCT FROM 'ERP')
       OR EXISTS (SELECT 1 FROM jsonb_array_elements(p->'departments') d JOIN erp_departments t ON t.dept_id = d->>'id'
                WHERE t.sync_source IS DISTINCT FROM 'ERP') THEN
        RAISE EXCEPTION 'ERP 동기화: 동기화 대상이 아닌 기존 행과 ID가 겹침';
    END IF;

    -- 부서: 상위 부서 FK 때문에 먼저 모두 넣고, 상위 관계는 그다음에 맞춘다
    INSERT INTO erp_departments (dept_id, company_code, dept_name, active_yn, sync_source)
    SELECT d->>'id', co, d->>'name', TRUE, 'ERP' FROM jsonb_array_elements(p->'departments') d
    ON CONFLICT (dept_id) DO UPDATE SET dept_name = EXCLUDED.dept_name, company_code = EXCLUDED.company_code, active_yn = TRUE;
    UPDATE erp_departments t SET parent_dept_id = NULLIF(d->>'parent', '')
      FROM jsonb_array_elements(p->'departments') d
     WHERE t.dept_id = d->>'id' AND t.parent_dept_id IS DISTINCT FROM NULLIF(d->>'parent', '');
    UPDATE erp_departments SET active_yn = FALSE
     WHERE sync_source = 'ERP' AND company_code = co AND active_yn
       AND dept_id NOT IN (SELECT d->>'id' FROM jsonb_array_elements(p->'departments') d);
    GET DIAGNOSTICS n_dept_off = ROW_COUNT;

    -- 직원: 사번이 곧 user_id (3단계 SSO 의 preferred_username 과 같은 값)
    INSERT INTO erp_users (user_id, erp_emp_no, primary_company, full_name, work_email, position_title, account_status, sync_source, synced_at_utc)
    SELECT u->>'id', u->>'id', co, u->>'name', u->>'email', u->>'title', 'ACTIVE', 'ERP', NOW() FROM jsonb_array_elements(p->'users') u
    ON CONFLICT (user_id) DO UPDATE SET full_name = EXCLUDED.full_name, work_email = EXCLUDED.work_email,
        position_title = EXCLUDED.position_title,
        primary_company = EXCLUDED.primary_company, account_status = 'ACTIVE', synced_at_utc = NOW();
    UPDATE erp_users SET account_status = 'RETIRED', synced_at_utc = NOW()
     WHERE sync_source = 'ERP' AND primary_company = co AND account_status <> 'RETIRED'
       AND user_id NOT IN (SELECT u->>'id' FROM jsonb_array_elements(p->'users') u);
    GET DIAGNOSTICS n_retired = ROW_COUNT;

    -- 배정: 소속(EMPLOYEE) + 자동 역할 − 보정 REMOVE + 보정 ADD
    CREATE TEMP TABLE gw_sync_desired ON COMMIT DROP AS
    SELECT u->>'id' AS user_id, u->>'dept' AS dept_id, 'EMPLOYEE'::varchar AS position_role, TRUE AS is_primary
      FROM jsonb_array_elements(p->'users') u
    UNION
    SELECT r->>'user', r->>'dept', r->>'role', (r->>'role') = 'DEPT_HEAD'
      FROM jsonb_array_elements(COALESCE(p->'roles', '[]'::jsonb)) r;
    DELETE FROM gw_sync_desired s USING erp_role_overrides o
     WHERE o.action = 'REMOVE' AND o.company_code = co
       AND (o.user_id, o.dept_id, o.position_role) = (s.user_id, s.dept_id, s.position_role);
    INSERT INTO gw_sync_desired
    SELECT o.user_id, o.dept_id, o.position_role, o.position_role = 'DEPT_HEAD'
      FROM erp_role_overrides o JOIN erp_users u ON u.user_id = o.user_id
     WHERE o.action = 'ADD' AND o.company_code = co AND u.sync_source = 'ERP' AND u.account_status = 'ACTIVE'
       AND NOT EXISTS (SELECT 1 FROM gw_sync_desired s
                        WHERE (s.user_id, s.dept_id, s.position_role) = (o.user_id, o.dept_id, o.position_role));

    INSERT INTO user_dept_assignments (user_id, company_code, dept_id, position_role, is_primary, valid_from_utc, valid_to_utc)
    SELECT user_id, co, dept_id, position_role, is_primary, NOW(), NULL FROM gw_sync_desired
    ON CONFLICT (user_id, company_code, dept_id, position_role) DO UPDATE SET
        is_primary     = EXCLUDED.is_primary,
        valid_from_utc = CASE WHEN user_dept_assignments.valid_to_utc IS NULL THEN user_dept_assignments.valid_from_utc ELSE NOW() END,
        valid_to_utc   = NULL
     WHERE user_dept_assignments.valid_to_utc IS NOT NULL OR user_dept_assignments.is_primary <> EXCLUDED.is_primary;
    GET DIAGNOSTICS n_assign_up = ROW_COUNT;
    UPDATE user_dept_assignments a SET valid_to_utc = NOW()
     WHERE a.company_code = co AND a.valid_to_utc IS NULL
       AND a.user_id IN (SELECT user_id FROM erp_users WHERE sync_source = 'ERP')
       AND NOT EXISTS (SELECT 1 FROM gw_sync_desired s
                        WHERE (s.user_id, s.dept_id, s.position_role) = (a.user_id, a.dept_id, a.position_role));
    GET DIAGNOSTICS n_assign_end = ROW_COUNT;

    RETURN jsonb_build_object(
        'company', co, 'departments', n_depts, 'departments_deactivated', n_dept_off,
        'users_active', n_users, 'users_retired', n_retired,
        'assignments_changed', n_assign_up, 'assignments_ended', n_assign_end,
        'dept_heads', (SELECT count(*) FROM gw_sync_desired WHERE position_role = 'DEPT_HEAD'),
        'entity_heads', (SELECT count(*) FROM gw_sync_desired WHERE position_role = 'ENTITY_HEAD'));
END
$$;
REVOKE ALL ON FUNCTION gw_sync_erp_directory(jsonb, numeric) FROM PUBLIC;
