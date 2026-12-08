-- =============================================================================
-- [전자결재 S01] 결재 코어 확장
-- - 상태 진입 시각·처리 기한(status_changed_at, due_at): 지연 판정은 조회 시 계산 (docs/contracts/work_links_spec.md 3절)
-- - 재기안(origin_doc_id), 공문(doc_kind = OUTBOUND) + 수신(approval_receipts)
-- - 후결(POST_APPROVAL), 부서 참조(DEPT_REFERENCE, target_dept_id), 전결 뒤 남은 단계 SKIPPED
-- - 역할 → 부서 매핑(approval_role_depts): 예) GA_TEAM(총무팀) = 법인별 총무 부서의 부서장
-- - 결재선이 합의로 끝나도 되는 양식 옵션(allow_trailing_agreement): 휴가신청서 "부서장 결재 → 총무팀 합의"
-- 멱등: 재실행 가능 (deploy.sh 7b 가 배포 때마다 다시 실행한다).
-- =============================================================================

-- ── 문서: 상태 진입 시각·기한·재기안 원문서·문서 종류 ─────────────────────
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS status_changed_at TIMESTAMPTZ;
-- 기존 문서는 완료 시각(없으면 기안 시각)을 상태 진입 시각으로 본다
UPDATE approval_documents SET status_changed_at = COALESCE(completed_at_utc, created_at_utc) WHERE status_changed_at IS NULL;
ALTER TABLE approval_documents ALTER COLUMN status_changed_at SET DEFAULT now();
ALTER TABLE approval_documents ALTER COLUMN status_changed_at SET NOT NULL;
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS due_at TIMESTAMPTZ;
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS origin_doc_id BIGINT REFERENCES approval_documents(doc_id);
ALTER TABLE approval_documents ADD COLUMN IF NOT EXISTS doc_kind VARCHAR(20) NOT NULL DEFAULT 'INTERNAL';
DO $$ BEGIN
    ALTER TABLE approval_documents ADD CONSTRAINT chk_approval_doc_kind CHECK (doc_kind IN ('INTERNAL', 'OUTBOUND'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ── 결재선 단계: 기한·부서 참조 ───────────────────────────────────────
ALTER TABLE approval_line_steps ADD COLUMN IF NOT EXISTS status_changed_at TIMESTAMPTZ;
ALTER TABLE approval_line_steps ADD COLUMN IF NOT EXISTS due_at TIMESTAMPTZ;
ALTER TABLE approval_line_steps ADD COLUMN IF NOT EXISTS target_dept_id VARCHAR(64);
-- 부서 참조 행만 사람 없이(부서 단위) 저장할 수 있다
ALTER TABLE approval_line_steps ALTER COLUMN approver_user_id DROP NOT NULL;
DO $$ BEGIN
    ALTER TABLE approval_line_steps ADD CONSTRAINT chk_approval_step_target CHECK (
        (step_type = 'DEPT_REFERENCE' AND target_dept_id IS NOT NULL) OR
        (step_type <> 'DEPT_REFERENCE' AND approver_user_id IS NOT NULL));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;
CREATE INDEX IF NOT EXISTS idx_approval_steps_dept_ref ON approval_line_steps (target_dept_id) WHERE step_type = 'DEPT_REFERENCE';

-- 회수(기안자가 첫 결재 전에 되돌림)만 결재선 행을 지운다: 아직 처리되지 않은 행만 지울 수 있게 DB가 한 번 더 막는다
GRANT DELETE ON approval_line_steps TO gw_app;
DROP POLICY IF EXISTS undecided_only_delete_approval_line_steps ON approval_line_steps;
CREATE POLICY undecided_only_delete_approval_line_steps ON approval_line_steps AS RESTRICTIVE FOR DELETE
    USING (decision_status IN ('PENDING', 'WAITING', 'UNREAD', 'READ'));

-- ── 양식 옵션: 결재선이 합의로 끝나도 되는가 ──────────────────────────
ALTER TABLE approval_form_templates ADD COLUMN IF NOT EXISTS allow_trailing_agreement BOOLEAN NOT NULL DEFAULT FALSE;

-- 휴가신청서: 부서장 결재 → 총무팀 합의 (운영과 같은 순서).
-- 관리자가 이미 결재선을 바꿨으면 덮어쓰지 않는다 (13번 시드 값 그대로일 때만 갱신).
UPDATE approval_form_templates
   SET default_steps_json = '[{"type":"APPROVAL","role":"DEPT_HEAD","timeoutHours":12},{"type":"AGREEMENT","role":"GA_TEAM","timeoutHours":24}]'::jsonb,
       allow_trailing_agreement = TRUE
 WHERE company_code = 'ALL' AND form_code = 'LEAVE_FORM'
   AND default_steps_json = '[{"role":"DEPT_HEAD","timeoutHours":12}]'::jsonb;

-- ── 역할 → 부서 매핑 (법인별) ─────────────────────────────────────
-- 매핑이 없으면 그 역할 단계는 결재선을 만들 수 없다(422, fail-closed). ERP 테이블은 건드리지 않는다.
CREATE TABLE IF NOT EXISTS approval_role_depts (
    company_code   VARCHAR(10) NOT NULL,
    role_code      VARCHAR(50) NOT NULL,
    dept_id        VARCHAR(64) NOT NULL,
    updated_by     VARCHAR(64) NOT NULL,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (company_code, role_code)
);
GRANT SELECT, INSERT, UPDATE, DELETE ON approval_role_depts TO gw_app;
ALTER TABLE approval_role_depts ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_role_depts FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_approval_role_depts ON approval_role_depts;
CREATE POLICY tenant_rls_approval_role_depts ON approval_role_depts
    USING (company_code = gw_current_company())
    WITH CHECK (company_code = gw_current_company());

-- ── 공문 수신 ───────────────────────────────────────────────────
-- 상신 때 WAITING 으로 만들고 최종 승인 때 RECEIVED 로 연다. 회수되면 CANCELLED. 같은 법인 부서만.
CREATE TABLE IF NOT EXISTS approval_receipts (
    receipt_id        BIGSERIAL PRIMARY KEY,
    company_code      VARCHAR(10) NOT NULL,
    doc_id            BIGINT      NOT NULL REFERENCES approval_documents(doc_id) ON DELETE CASCADE,
    receiver_dept_id  VARCHAR(64) NOT NULL,
    status            VARCHAR(20) NOT NULL DEFAULT 'WAITING'
                      CHECK (status IN ('WAITING', 'RECEIVED', 'ASSIGNED', 'DONE', 'CANCELLED')),
    assignee_user_id  VARCHAR(64),
    received_at_utc   TIMESTAMPTZ,
    status_changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (doc_id, receiver_dept_id)
);
CREATE INDEX IF NOT EXISTS idx_approval_receipts_dept ON approval_receipts (company_code, receiver_dept_id, status);
GRANT SELECT, INSERT, UPDATE ON approval_receipts TO gw_app;
GRANT USAGE, SELECT ON SEQUENCE approval_receipts_receipt_id_seq TO gw_app;
ALTER TABLE approval_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_receipts FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_rls_approval_receipts ON approval_receipts;
CREATE POLICY tenant_rls_approval_receipts ON approval_receipts
    USING (company_code = gw_current_company())
    WITH CHECK (company_code = gw_current_company());
