-- =============================================================================
-- S04 양식 관리 리뉴얼 · 구 양식 변환 (재실행 가능)
-- - approval_form_templates.updated_by / updated_at_utc: 양식 관리 목록의 "마지막 수정자·일시".
--   기존 행은 만든 사람·시각으로 채운다. 앱이 정보 저장·버전 작업 때 함께 갱신한다.
-- - approval_form_versions.origin: 버전 출처 (MANUAL 직접 설계 / V1_UPGRADE v1→v2 변환 / HTML_IMPORT 구 양식 HTML 가져오기).
--   source_file_name: HTML 가져오기의 원본 파일명(검증 통과한 이름만). 파일 자체는 저장하지 않는다.
-- - 기존 표에 컬럼만 추가한다. FORCE RLS 정책·gw_app 권한(SELECT/INSERT/UPDATE)은 그대로다.
-- =============================================================================

ALTER TABLE approval_form_templates ADD COLUMN IF NOT EXISTS updated_by VARCHAR(64);
ALTER TABLE approval_form_templates ADD COLUMN IF NOT EXISTS updated_at_utc TIMESTAMPTZ;
UPDATE approval_form_templates
   SET updated_by = COALESCE(updated_by, created_by),
       updated_at_utc = COALESCE(updated_at_utc, created_at_utc)
 WHERE updated_by IS NULL OR updated_at_utc IS NULL;

ALTER TABLE approval_form_versions ADD COLUMN IF NOT EXISTS origin VARCHAR(20) NOT NULL DEFAULT 'MANUAL';
ALTER TABLE approval_form_versions ADD COLUMN IF NOT EXISTS source_file_name VARCHAR(200);
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approval_form_versions_origin_check') THEN
    ALTER TABLE approval_form_versions ADD CONSTRAINT approval_form_versions_origin_check
      CHECK (origin IN ('MANUAL', 'V1_UPGRADE', 'HTML_IMPORT'));
  END IF;
END
$$;
