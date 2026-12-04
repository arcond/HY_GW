-- =============================================================================
-- [4계층] 나의 결재선 (기안자가 자주 쓰는 결재선을 이름 붙여 저장)
-- - 법인 단위 RLS + 앱에서 owner_user_id = 본인 조건. 다른 사람의 결재선은 보지도 지우지도 못한다.
-- - line_json: {"entries":[{"type":"APPROVAL|AGREEMENT","userId":"..."}],"agreementMode":"SEQUENTIAL|PARALLEL"}
--   저장된 사람은 불러와 상신할 때 다시 검증한다 (그사이 퇴사·이동한 사람은 거부).
-- 멱등: 재실행 가능.
-- =============================================================================
CREATE TABLE IF NOT EXISTS personal_approval_lines (
    line_id       BIGSERIAL PRIMARY KEY,
    company_code  VARCHAR(10)  NOT NULL REFERENCES companies(company_code),
    owner_user_id VARCHAR(64)  NOT NULL REFERENCES erp_users(user_id),
    line_name     VARCHAR(100) NOT NULL,
    line_json     JSONB        NOT NULL,
    updated_utc   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (company_code, owner_user_id, line_name)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON personal_approval_lines TO gw_app;
GRANT USAGE, SELECT ON SEQUENCE personal_approval_lines_line_id_seq TO gw_app;

ALTER TABLE personal_approval_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE personal_approval_lines FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_personal_approval_lines ON personal_approval_lines;
CREATE POLICY tenant_rls_personal_approval_lines ON personal_approval_lines
    USING (company_code = gw_current_company())
    WITH CHECK (company_code = gw_current_company());
