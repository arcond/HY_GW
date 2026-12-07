-- =============================================================================
-- [전자결재] 문서 댓글
-- - 상신된 문서에 기안자·결재선·참조·(승인 뒤) 열람자가 남긴다. 자기 댓글만 지운다.
-- - 볼 수 있는지는 첨부 다운로드와 같은 규칙(ApprovalController.downloadDecision)으로 서버가 판정한다.
-- 멱등: 재실행 가능.
-- =============================================================================
CREATE TABLE IF NOT EXISTS approval_comments (
    comment_id     BIGSERIAL PRIMARY KEY,
    doc_id         BIGINT        NOT NULL REFERENCES approval_documents(doc_id) ON DELETE CASCADE,
    company_code   VARCHAR(10)   NOT NULL,
    author_user_id VARCHAR(64)   NOT NULL,
    body           VARCHAR(2000) NOT NULL,
    created_at_utc TIMESTAMPTZ   NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);
CREATE INDEX IF NOT EXISTS idx_approval_comments_doc ON approval_comments (doc_id, comment_id);

GRANT SELECT, INSERT, DELETE ON approval_comments TO gw_app;
GRANT USAGE, SELECT ON SEQUENCE approval_comments_comment_id_seq TO gw_app;

ALTER TABLE approval_comments ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_comments FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_approval_comments ON approval_comments;
CREATE POLICY tenant_rls_approval_comments ON approval_comments
    USING (company_code = gw_current_company())
    WITH CHECK (company_code = gw_current_company());
