#!/bin/sh
# =============================================================================
# [4계층] 애플리케이션 전용 DB 계정 생성
# - POSTGRES_USER(소유자/슈퍼유저)는 스키마 관리 전용이며, 애플리케이션은 반드시 gw_app으로 접속한다.
# - gw_app은 NOSUPERUSER / NOBYPASSRLS 이므로 RLS 정책이 실제로 적용된다.
# - 비밀번호는 컨테이너 환경변수 GW_APP_DB_PASSWORD 로만 전달한다 (SQL 파일에 기록하지 않음).
# =============================================================================
set -eu

if [ -z "${GW_APP_DB_PASSWORD:-}" ]; then
  echo "GW_APP_DB_PASSWORD 환경변수가 필요합니다." >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v app_password="$GW_APP_DB_PASSWORD" -v db_name="$POSTGRES_DB" <<'EOSQL'
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'gw_app') THEN
    CREATE ROLE gw_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT;
  END IF;
END
$$;
ALTER ROLE gw_app WITH LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD :'app_password';
GRANT CONNECT ON DATABASE :"db_name" TO gw_app;
EOSQL
