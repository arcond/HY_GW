-- =============================================================================
-- [4계층] ERP SSOT 조직도/계정, 1:N 겸직, RBAC 권한, 중앙 감사로그, Outbox 스키마
-- =============================================================================
CREATE TABLE IF NOT EXISTS companies (
    company_code   VARCHAR(10) PRIMARY KEY,
    company_name   VARCHAR(100) NOT NULL,
    default_tz     VARCHAR(50)  NOT NULL,
    default_locale VARCHAR(10)  NOT NULL,
    mail_provider  VARCHAR(30)  NOT NULL DEFAULT 'M365',
    created_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

INSERT INTO companies (company_code, company_name, default_tz, default_locale, mail_provider) VALUES
    ('KR', '한국 본사', 'Asia/Seoul', 'ko-KR', 'M365'),
    ('CN', '중국 법인', 'Asia/Shanghai', 'zh-CN', 'M365'),
    ('VN', '베트남 법인', 'Asia/Ho_Chi_Minh', 'vi-VN', 'M365'),
    ('ID', '인도네시아 법인', 'Asia/Jakarta', 'id-ID', 'M365')
ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS erp_users (
    user_id            VARCHAR(64) PRIMARY KEY,
    erp_emp_no         VARCHAR(50) UNIQUE NOT NULL,
    primary_company    VARCHAR(10) NOT NULL REFERENCES companies(company_code),
    full_name          VARCHAR(100) NOT NULL,
    work_email         VARCHAR(150) UNIQUE NOT NULL,
    employment_type    VARCHAR(30)  NOT NULL DEFAULT 'REGULAR',
    account_status     VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    preferred_tz       VARCHAR(50)  NOT NULL DEFAULT 'Asia/Seoul',
    synced_at_utc      TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

CREATE TABLE IF NOT EXISTS erp_departments (
    dept_id        VARCHAR(64) PRIMARY KEY,
    company_code   VARCHAR(10) NOT NULL REFERENCES companies(company_code),
    parent_dept_id VARCHAR(64) REFERENCES erp_departments(dept_id),
    dept_name      VARCHAR(100) NOT NULL,
    active_yn      BOOLEAN NOT NULL DEFAULT TRUE
);

-- 1:N 겸직 및 매트릭스 조직 매핑
CREATE TABLE IF NOT EXISTS user_dept_assignments (
    assignment_id  BIGSERIAL PRIMARY KEY,
    user_id        VARCHAR(64) NOT NULL REFERENCES erp_users(user_id),
    company_code   VARCHAR(10) NOT NULL REFERENCES companies(company_code),
    dept_id        VARCHAR(64) NOT NULL REFERENCES erp_departments(dept_id),
    position_role  VARCHAR(50) NOT NULL,
    is_primary     BOOLEAN     NOT NULL DEFAULT FALSE,
    valid_from_utc TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    valid_to_utc   TIMESTAMPTZ,
    UNIQUE (user_id, company_code, dept_id, position_role)
);

-- 트랜잭셔널 아웃박스 테이블 (click2approve IEventOutboxRepository 패턴 반영)
-- 결재 승인/반려·퇴사 이벤트와 메일 알림/감사 로그 발행을 원자적으로 보장합니다.
CREATE TABLE IF NOT EXISTS event_outbox (
    outbox_id      BIGSERIAL PRIMARY KEY,
    company_code   VARCHAR(10) NOT NULL,
    aggregate_type VARCHAR(60) NOT NULL, -- APPROVAL_DOC, BOARD_POST, ERP_USER
    aggregate_id   VARCHAR(80) NOT NULL,
    event_type     VARCHAR(80) NOT NULL, -- APPROVAL_DECIDED, MAIL_NOTIFY, USER_RETIRED
    payload_json   JSONB       NOT NULL,
    published_yn   BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

CREATE TABLE IF NOT EXISTS central_audit_logs (
    audit_id       BIGSERIAL PRIMARY KEY,
    occurred_utc   TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    trace_id       VARCHAR(64) NOT NULL,
    actor_user_id  VARCHAR(64) NOT NULL,
    company_code   VARCHAR(10) NOT NULL,
    source_ip      VARCHAR(64) NOT NULL,
    edge_region    VARCHAR(20),
    service_name   VARCHAR(60) NOT NULL,
    resource_type  VARCHAR(50) NOT NULL,
    resource_id    VARCHAR(100),
    action_code    VARCHAR(50) NOT NULL,
    decision       VARCHAR(20) NOT NULL,
    detail_json    JSONB
);
