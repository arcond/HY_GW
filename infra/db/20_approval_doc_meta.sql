-- =============================================================================
-- [S03.1] 전자결재 문서정보: 공개여부·보존연한 (우측 사이드바 문서정보 탭)
-- - is_public: 공개여부. 이번 세션은 저장·표시만 한다. 열람 권한에는 아직 반영하지 않는다
--   (공개 문서함·전사/부서문서함 세션에서 ResourceAuthorizer 와 함께 정한다).
-- - retention_years: 문서별 보존연한(년). NULL 이면 양식 기본값(schema_json.retentionYears), 0 은 영구.
-- - 기존 approval_documents 에 컬럼만 더한다. FORCE RLS(company_code = gw_current_company())와 gw_app 권한은 그대로다.
-- - 값 변경은 앱이 임시 저장(DRAFT) 문서에서만 받는다 (requireOwnDraft, 상신 뒤 409).
-- 멱등: 재실행 가능.
-- =============================================================================
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS is_public BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS retention_years SMALLINT;

DO $$ BEGIN
    ALTER TABLE approval_documents ADD CONSTRAINT chk_approval_doc_retention
        CHECK (retention_years IS NULL OR retention_years IN (0, 1, 3, 5, 10, 30));
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;
