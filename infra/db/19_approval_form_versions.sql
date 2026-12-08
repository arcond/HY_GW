-- =============================================================================
-- S02 양식 엔진: 양식 정의 버전 관리 (재실행 가능)
-- - approval_form_versions: 양식 정의(schema_json)의 버전. DRAFT → PUBLISHED → RETIRED.
--   게시된 버전의 정의는 바꿀 수 없다 (트리거). 상태 전이만 허용한다.
-- - approval_form_templates.current_version_id: 새 기안이 쓰는 게시 버전.
--   templates.schema_json 은 호환을 위해 current 버전과 같은 값을 유지한다 (게시 때 앱이 함께 갱신).
-- - approval_documents.form_version_id: 기안(저장·상신) 시점의 버전 (S02 이후 문서만, 옛 문서는 NULL).
--   문서는 계속 payload_json.fieldDefs 스냅샷으로 열린다 (불변식).
-- - RLS: 양식과 같은 shared_global (ALL 버전은 누구나 읽고, 쓰기는 SYSTEM_ADMIN 트랜잭션만).
-- =============================================================================

CREATE TABLE IF NOT EXISTS approval_form_versions (
    version_id        BIGSERIAL PRIMARY KEY,
    company_code      VARCHAR(10) NOT NULL,
    form_id           BIGINT      NOT NULL REFERENCES approval_form_templates(form_id),
    version_no        INT         NOT NULL CHECK (version_no > 0),
    schema_json       JSONB       NOT NULL,
    status            VARCHAR(20) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
    created_by        VARCHAR(64) NOT NULL,
    created_at_utc    TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at_utc  TIMESTAMPTZ,
    UNIQUE (form_id, version_no)
);

-- 버전 보호 트리거
-- - INSERT: 법인 코드는 부모 양식에서 가져온다 (요청 값으로 다른 법인 버전을 만들 수 없음). 보이지 않는 양식이면 거부.
-- - UPDATE: 양식·번호·법인은 바꿀 수 없고, DRAFT 가 아니면 정의를 바꿀 수 없다.
--           상태는 DRAFT→PUBLISHED, PUBLISHED→RETIRED 만 허용한다.
CREATE OR REPLACE FUNCTION gw_approval_form_version_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    SELECT company_code INTO NEW.company_code FROM approval_form_templates WHERE form_id = NEW.form_id;
    IF NEW.company_code IS NULL THEN
      RAISE EXCEPTION 'approval form % not found', NEW.form_id;
    END IF;
    RETURN NEW;
  END IF;
  IF NEW.form_id <> OLD.form_id OR NEW.version_no <> OLD.version_no OR NEW.company_code <> OLD.company_code THEN
    RAISE EXCEPTION 'approval form version identity is immutable';
  END IF;
  IF OLD.status <> 'DRAFT' AND NEW.schema_json IS DISTINCT FROM OLD.schema_json THEN
    RAISE EXCEPTION 'published approval form version is immutable';
  END IF;
  IF NEW.status <> OLD.status AND NOT (
       (OLD.status = 'DRAFT' AND NEW.status = 'PUBLISHED') OR
       (OLD.status = 'PUBLISHED' AND NEW.status = 'RETIRED')) THEN
    RAISE EXCEPTION 'invalid approval form version status change % -> %', OLD.status, NEW.status;
  END IF;
  RETURN NEW;
END
$$;

DROP TRIGGER IF EXISTS trg_approval_form_version_guard ON approval_form_versions;
CREATE TRIGGER trg_approval_form_version_guard
  BEFORE INSERT OR UPDATE ON approval_form_versions
  FOR EACH ROW EXECUTE FUNCTION gw_approval_form_version_guard();

-- 최소 권한: 지우지 않는다 (폐기는 RETIRED)
GRANT SELECT, INSERT, UPDATE ON approval_form_versions TO gw_app;
GRANT USAGE, SELECT ON SEQUENCE approval_form_versions_version_id_seq TO gw_app;

ALTER TABLE approval_form_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_form_versions FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_approval_form_versions ON approval_form_versions;
CREATE POLICY tenant_rls_approval_form_versions ON approval_form_versions
  USING (company_code = 'ALL' OR company_code = gw_current_company())
  WITH CHECK (company_code = gw_current_company() OR (company_code = 'ALL' AND gw_global_write_allowed()));

ALTER TABLE approval_form_templates ADD COLUMN IF NOT EXISTS current_version_id BIGINT REFERENCES approval_form_versions(version_id);
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS form_version_id BIGINT REFERENCES approval_form_versions(version_id);

-- 기존 양식(7종 포함)의 정의를 version 1(게시)로 복사한다. 내용은 바꾸지 않는다.
INSERT INTO approval_form_versions (form_id, version_no, schema_json, status, created_by, published_at_utc)
SELECT f.form_id, 1, f.schema_json, 'PUBLISHED', 'SYSTEM', now()
  FROM approval_form_templates f
 WHERE NOT EXISTS (SELECT 1 FROM approval_form_versions v WHERE v.form_id = f.form_id);

UPDATE approval_form_templates f
   SET current_version_id = v.version_id
  FROM approval_form_versions v
 WHERE f.current_version_id IS NULL AND v.form_id = f.form_id AND v.version_no = 1;

-- 버전이 정의의 기준이다: 배포 때 다시 도는 시드(13·15)가 schema_json 을 덮어써도 current 버전 값으로 되돌린다
-- (관리자가 게시한 정의를 시드가 지우지 않게 한다. 시드 정의를 바꾸려면 새 버전을 추가하는 스크립트를 쓴다)
UPDATE approval_form_templates f
   SET schema_json = v.schema_json
  FROM approval_form_versions v
 WHERE v.version_id = f.current_version_id AND f.schema_json IS DISTINCT FROM v.schema_json;
