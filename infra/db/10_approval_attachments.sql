-- =============================================================================
-- [4계층] 전자결재 첨부파일
-- - 임시 저장(DRAFT) 문서에만 기안자가 올리고 지운다. 상신 뒤에는 바꿀 수 없다.
-- - 보안등급은 저장하지 않고 다운로드 때 문서 등급으로 판정한다 (문서 등급과 어긋날 일이 없다).
-- - 파일 본문은 게시판과 같은 저장소(UUID 키)에 둔다.
-- 멱등: 재실행 가능.
-- =============================================================================
CREATE TABLE IF NOT EXISTS approval_attachments (
    file_id         BIGSERIAL PRIMARY KEY,
    doc_id          BIGINT       NOT NULL REFERENCES approval_documents(doc_id) ON DELETE CASCADE,
    company_code    VARCHAR(10)  NOT NULL,
    original_name   VARCHAR(255) NOT NULL,
    stored_key      VARCHAR(255) UNIQUE NOT NULL,
    content_type    VARCHAR(100) NOT NULL,
    file_size_bytes BIGINT       NOT NULL,
    uploaded_by     VARCHAR(64)  NOT NULL,
    uploaded_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);
CREATE INDEX IF NOT EXISTS idx_approval_attachments_doc ON approval_attachments (doc_id);

-- 임시 저장 중 첨부 삭제만 허용하므로 DELETE를 준다 (문서·결재선 테이블에는 여전히 DELETE 없음)
GRANT SELECT, INSERT, DELETE ON approval_attachments TO gw_app;
GRANT USAGE, SELECT ON SEQUENCE approval_attachments_file_id_seq TO gw_app;

ALTER TABLE approval_attachments ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_attachments FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_approval_attachments ON approval_attachments;
CREATE POLICY tenant_rls_approval_attachments ON approval_attachments
    USING (company_code = gw_current_company())
    WITH CHECK (company_code = gw_current_company());
