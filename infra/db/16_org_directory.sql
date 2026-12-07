-- =============================================================================
-- 조직도 명부 (조직도의 기준, 표시 전용)
-- - 원본: 기존 그룹웨어 조직도 CSV(부서·구성원). 개인정보라 저장소에 넣지 않고 서버에서
--   deploy/hytest/erp-sync/run-org-import.sh 로 가져온다. 다시 가져오면 통째로 바뀐다.
-- - 조직도 = 이 명부의 부서·사람 전부 + "신규 ERP 직원"(가져올 때 ERP 에 없던 재직자).
--   가져올 때 있던 ERP 직원 목록을 org_directory_erp_baseline 에 남겨, 그 뒤 ERP 동기화로 새로 생긴 사람만 더한다
--   (ERP 에는 실제로 그만둔 사람이 재직으로 남아 있을 수 있어 명부를 기준으로 삼는다, 2026-12-07 사용자 결정).
-- - 권한·결재선에는 쓰지 않는다 (로그인·결재는 ERP 동기화 사용자만).
-- 멱등: 재실행 가능.
-- =============================================================================
CREATE TABLE IF NOT EXISTS org_directory_depts (
    dept_id        VARCHAR(64)  PRIMARY KEY,
    parent_dept_id VARCHAR(64),
    dept_name      VARCHAR(100) NOT NULL,
    sort_order     INT          NOT NULL
);
ALTER TABLE org_directory_depts DROP COLUMN IF EXISTS show_in_chart; -- 12-07 첫 판(해외 사업장만 표시)의 열

CREATE TABLE IF NOT EXISTS org_directory_people (
    person_id      VARCHAR(64)  NOT NULL,
    dept_id        VARCHAR(64)  NOT NULL REFERENCES org_directory_depts(dept_id) ON DELETE CASCADE,
    full_name      VARCHAR(100) NOT NULL,
    position_title VARCHAR(50),
    work_email     VARCHAR(150),
    ext_phone      VARCHAR(30),
    mobile_phone   VARCHAR(30),
    sort_order     INT          NOT NULL,
    PRIMARY KEY (person_id, dept_id)
);

CREATE TABLE IF NOT EXISTS org_directory_erp_baseline (
    user_id VARCHAR(64) PRIMARY KEY
);

GRANT SELECT ON org_directory_depts, org_directory_people, org_directory_erp_baseline TO gw_app;

-- 호출: 소유자 계정(gw_owner)으로 SELECT gw_import_org_directory(<org_csv_import.py 결과 jsonb>);
CREATE OR REPLACE FUNCTION gw_import_org_directory(p jsonb)
RETURNS jsonb LANGUAGE plpgsql AS $$
BEGIN
    IF COALESCE(jsonb_array_length(p->'departments'), 0) = 0 OR COALESCE(jsonb_array_length(p->'people'), 0) = 0 THEN
        RAISE EXCEPTION '조직도 명부: 빈 입력';
    END IF;
    DELETE FROM org_directory_depts; -- 구성원은 CASCADE
    INSERT INTO org_directory_depts (dept_id, parent_dept_id, dept_name, sort_order)
    SELECT d->>'id', NULLIF(d->>'parent', ''), d->>'name', (d->>'order')::int
      FROM jsonb_array_elements(p->'departments') d;
    INSERT INTO org_directory_people (person_id, dept_id, full_name, position_title, work_email, ext_phone, mobile_phone, sort_order)
    SELECT u->>'id', u->>'dept', u->>'name', NULLIF(u->>'title', ''), NULLIF(u->>'email', ''),
           NULLIF(u->>'ext', ''), NULLIF(u->>'mobile', ''), (u->>'order')::int
      FROM jsonb_array_elements(p->'people') u;
    -- 지금 ERP 에 있는 사람(상태 무관)은 "신규"가 아니다
    DELETE FROM org_directory_erp_baseline;
    INSERT INTO org_directory_erp_baseline SELECT user_id FROM erp_users WHERE sync_source = 'ERP';
    RETURN jsonb_build_object(
        'departments', (SELECT count(*) FROM org_directory_depts),
        'people', (SELECT count(*) FROM org_directory_people),
        'erp_baseline', (SELECT count(*) FROM org_directory_erp_baseline));
END
$$;
REVOKE ALL ON FUNCTION gw_import_org_directory(jsonb) FROM PUBLIC;
