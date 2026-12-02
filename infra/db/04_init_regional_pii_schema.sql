-- 중국 PIPL / 베트남 개인정보보호법 국외이전 규제 대응: 국가별 민감 PII 분리 스키마
CREATE SCHEMA IF NOT EXISTS pii_cn_local;
CREATE SCHEMA IF NOT EXISTS pii_vn_local;

CREATE TABLE IF NOT EXISTS pii_cn_local.employee_sensitive_profiles (
    erp_emp_no        VARCHAR(50) PRIMARY KEY,
    national_id_enc   BYTEA NOT NULL,
    local_address_enc BYTEA,
    bank_account_enc  BYTEA,
    updated_at_utc    TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

CREATE TABLE IF NOT EXISTS pii_vn_local.employee_sensitive_profiles (
    erp_emp_no        VARCHAR(50) PRIMARY KEY,
    national_id_enc   BYTEA NOT NULL,
    local_address_enc BYTEA,
    bank_account_enc  BYTEA,
    updated_at_utc    TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);
