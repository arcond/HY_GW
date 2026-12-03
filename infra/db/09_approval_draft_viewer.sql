-- =============================================================================
-- [4계층] 전자결재 임시 저장 · 긴급 · 문서번호 · 열람자
-- - 상태: DRAFT(임시 저장, 기안자만 보임), DISCARDED(임시 저장 삭제 = 소프트 삭제, gw_app에 DELETE 권한 없음)
-- - 문서번호는 상신 시점에 시퀀스로 부여한다 (임시 저장 문서는 NULL, UNIQUE는 NULL 중복 허용)
-- - 열람자(step_type VIEWER): step_order 0, UNREAD/READ. 최종 승인 뒤에만 문서를 볼 수 있다 (앱에서 판정)
-- 멱등: 재실행 가능.
-- =============================================================================
ALTER TABLE approval_documents ALTER COLUMN doc_no DROP NOT NULL;
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS is_urgent BOOLEAN NOT NULL DEFAULT FALSE;

CREATE SEQUENCE IF NOT EXISTS approval_doc_no_seq;
GRANT USAGE, SELECT ON SEQUENCE approval_doc_no_seq TO gw_app;

CREATE INDEX IF NOT EXISTS idx_approval_documents_drafter_status
    ON approval_documents (company_code, drafter_user_id, status);
