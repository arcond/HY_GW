-- =============================================================================
-- [4계층] 전자결재 스키마 (SunghoPaint 계층형 양식 + JoinWorkGW 대결 + workflow-approval-system 이력 + RLS)
-- =============================================================================
CREATE TABLE IF NOT EXISTS approval_form_categories (
    category_id    BIGSERIAL PRIMARY KEY,
    company_code   VARCHAR(10)  NOT NULL,
    category_code  VARCHAR(50)  NOT NULL,
    category_name  VARCHAR(100) NOT NULL,
    sort_order     INT          NOT NULL DEFAULT 1,
    active_yn      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    UNIQUE (company_code, category_code)
);

CREATE TABLE IF NOT EXISTS approval_form_templates (
    form_id            BIGSERIAL PRIMARY KEY,
    category_id        BIGINT       NOT NULL REFERENCES approval_form_categories(category_id),
    company_code       VARCHAR(10)  NOT NULL,
    form_code          VARCHAR(50)  NOT NULL,
    form_name          VARCHAR(150) NOT NULL,
    workflow_type      VARCHAR(30)  NOT NULL DEFAULT 'STANDARD', -- STANDARD, FAST_TRACK, CRITICAL (approval-work-flow- 패턴)
    schema_json        JSONB        NOT NULL,
    default_steps_json JSONB,       -- [{"role":"DEPT_HEAD","timeoutHours":24},{"role":"ENTITY_HEAD","timeoutHours":48}]
    min_security_level VARCHAR(20)  NOT NULL DEFAULT 'INTERNAL',
    active_yn          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by         VARCHAR(64)  NOT NULL,
    created_at_utc     TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    UNIQUE (company_code, form_code)
);

-- 대결(위임) 관리 테이블 (JoinWorkGW AgencyVO 패턴 + 법인/기간 제한)
CREATE TABLE IF NOT EXISTS approval_agencies (
    agency_id          BIGSERIAL PRIMARY KEY,
    company_code       VARCHAR(10) NOT NULL,
    granter_user_id    VARCHAR(64) NOT NULL, -- 원 결재자 (위임자)
    agency_user_id     VARCHAR(64) NOT NULL, -- 대결자
    agency_scope       VARCHAR(30) NOT NULL DEFAULT 'INTERNAL', -- 대결 허용 최대 보안등급
    valid_from_utc     TIMESTAMPTZ NOT NULL,
    valid_to_utc       TIMESTAMPTZ NOT NULL,
    active_yn          BOOLEAN     NOT NULL DEFAULT TRUE
);

CREATE TABLE IF NOT EXISTS approval_documents (
    doc_id             BIGSERIAL PRIMARY KEY,
    doc_no             VARCHAR(60)  UNIQUE NOT NULL,
    company_code       VARCHAR(10)  NOT NULL,
    dept_id            VARCHAR(64)  NOT NULL,
    form_id            BIGINT       NOT NULL REFERENCES approval_form_templates(form_id),
    drafter_user_id    VARCHAR(64)  NOT NULL,
    title              VARCHAR(255) NOT NULL,
    payload_json       JSONB        NOT NULL,
    security_level     VARCHAR(20)  NOT NULL DEFAULT 'INTERNAL',
    status             VARCHAR(30)  NOT NULL DEFAULT 'IN_PROGRESS',
    current_step_order INT          NOT NULL DEFAULT 1,
    created_at_utc     TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    completed_at_utc   TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS approval_line_steps (
    step_id            BIGSERIAL PRIMARY KEY,
    doc_id             BIGINT      NOT NULL REFERENCES approval_documents(doc_id) ON DELETE CASCADE,
    company_code       VARCHAR(10) NOT NULL,
    step_order         INT         NOT NULL,
    approver_user_id   VARCHAR(64) NOT NULL,
    acted_by_user_id   VARCHAR(64), -- 대결 처리 시 실제 결재자 기록
    step_type          VARCHAR(20) NOT NULL DEFAULT 'APPROVAL', -- APPROVAL, AGREEMENT, REFERENCE
    sla_timeout_hours  INT         NOT NULL DEFAULT 24,
    decision_status    VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    comment            TEXT,
    decided_at_utc     TIMESTAMPTZ
);

-- 결재 상태 전이 이력 테이블 (workflow-approval-system ApprovalHistory 패턴)
CREATE TABLE IF NOT EXISTS approval_histories (
    history_id         BIGSERIAL PRIMARY KEY,
    doc_id             BIGINT      NOT NULL REFERENCES approval_documents(doc_id) ON DELETE CASCADE,
    company_code       VARCHAR(10) NOT NULL,
    actor_user_id      VARCHAR(64) NOT NULL,
    action_type        VARCHAR(30) NOT NULL, -- SUBMIT, APPROVE, REJECT, DELEGATE, ARBITRARY
    step_order         INT         NOT NULL,
    from_status        VARCHAR(30) NOT NULL,
    to_status          VARCHAR(30) NOT NULL,
    comments           TEXT,
    occurred_at_utc    TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

-- [4계층 DB 행 수준 격리(RLS)] 트랜잭션 세션 변수와 일치하는 법인 행만 조회/수정 허용
ALTER TABLE approval_documents ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_rls_approval_documents ON approval_documents
    USING (company_code = current_setting('app.current_company_code', true));

-- [SunghoPaint_Groupware SignatureController 패턴] 임직원 전자서명(Base64 PNG) 테이블
CREATE TABLE IF NOT EXISTS user_signatures (
    signature_id    BIGSERIAL PRIMARY KEY,
    user_id         VARCHAR(64) NOT NULL,
    company_code    VARCHAR(10) NOT NULL,
    mime_type       VARCHAR(30) NOT NULL DEFAULT 'image/png',
    image_base64    TEXT        NOT NULL, -- Canvas 또는 PNG 업로드 검증 후 Base64 저장
    sha256_checksum VARCHAR(64) NOT NULL, -- 서명 위변조 검증용 해시
    active_yn       BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_at_utc  TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    UNIQUE (user_id, company_code)
);

ALTER TABLE user_signatures ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_rls_user_signatures ON user_signatures
    USING (company_code = current_setting('app.current_company_code', true));
