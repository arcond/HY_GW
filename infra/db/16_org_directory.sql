-- =============================================================================
-- 조직도 보조 명부 (표시 전용)
-- - 원본: 기존 그룹웨어 조직도 CSV(부서·구성원). 개인정보라 저장소에 넣지 않고 서버에서
--   deploy/hytest/erp-sync/run-org-import.sh 로 가져온다. 다시 가져오면 통째로 바뀐다.
-- - 쓰임: (1) ERP 에 없는 해외 사업장(show_in_chart) 을 조직도에 표시,
--         (2) 본사 ERP 직원에게 연락처(이메일·내선·휴대)와 표시 순서를 붙임 (이름+부서명이 하나로 맞을 때만).
-- - 권한·결재선에는 쓰지 않는다 (로그인·결재는 ERP 동기화 사용자만).
-- 멱등: 재실행 가능.
-- =============================================================================
CREATE TABLE IF NOT EXISTS org_directory_depts (
    dept_id        VARCHAR(64)  PRIMARY KEY,
    parent_dept_id VARCHAR(64),
    dept_name      VARCHAR(100) NOT NULL,
    sort_order     INT          NOT NULL,
    show_in_chart  BOOLEAN      NOT NULL DEFAULT FALSE
);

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

GRANT SELECT ON org_directory_depts, org_directory_people TO gw_app;

-- 호출: 소유자 계정(gw_owner)으로 SELECT gw_import_org_directory(<org_csv_import.py 결과 jsonb>);
CREATE OR REPLACE FUNCTION gw_import_org_directory(p jsonb)
RETURNS jsonb LANGUAGE plpgsql AS $$
BEGIN
    IF COALESCE(jsonb_array_length(p->'departments'), 0) = 0 OR COALESCE(jsonb_array_length(p->'people'), 0) = 0 THEN
        RAISE EXCEPTION '조직도 명부: 빈 입력';
    END IF;
    DELETE FROM org_directory_depts; -- 구성원은 CASCADE
    INSERT INTO org_directory_depts (dept_id, parent_dept_id, dept_name, sort_order, show_in_chart)
    SELECT d->>'id', NULLIF(d->>'parent', ''), d->>'name', (d->>'order')::int, COALESCE((d->>'show')::boolean, FALSE)
      FROM jsonb_array_elements(p->'departments') d;
    INSERT INTO org_directory_people (person_id, dept_id, full_name, position_title, work_email, ext_phone, mobile_phone, sort_order)
    SELECT u->>'id', u->>'dept', u->>'name', NULLIF(u->>'title', ''), NULLIF(u->>'email', ''),
           NULLIF(u->>'ext', ''), NULLIF(u->>'mobile', ''), (u->>'order')::int
      FROM jsonb_array_elements(p->'people') u;
    RETURN jsonb_build_object(
        'departments', (SELECT count(*) FROM org_directory_depts),
        'departments_shown', (SELECT count(*) FROM org_directory_depts WHERE show_in_chart),
        'people', (SELECT count(*) FROM org_directory_people),
        'people_shown', (SELECT count(*) FROM org_directory_people p JOIN org_directory_depts d USING (dept_id) WHERE d.show_in_chart));
END
$$;
REVOKE ALL ON FUNCTION gw_import_org_directory(jsonb) FROM PUBLIC;
