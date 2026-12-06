#!/bin/sh
# =============================================================================
# Keycloak 전용 DB·계정 (hytest 운영 모드: Keycloak이 H2 대신 PostgreSQL에 저장)
# - KEYCLOAK_DB_PASSWORD 가 없으면(로컬 개발: start-dev + H2) 아무것도 하지 않는다.
# - 다시 실행해도 된다: 새 볼륨이면 초기화 때, 기존 볼륨이면 deploy.sh 가 docker exec 로 실행한다.
# - 그룹웨어 DB(groupware)와 분리: keycloak 계정은 keycloak DB만 소유하고 groupware 테이블 권한은 없다.
# =============================================================================
set -eu

[ -n "${KEYCLOAK_DB_PASSWORD:-}" ] || { echo "KEYCLOAK_DB_PASSWORD 없음: Keycloak DB 생략 (dev 모드)"; exit 0; }

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v kc_password="$KEYCLOAK_DB_PASSWORD" <<'EOSQL'
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'keycloak') THEN
    CREATE ROLE keycloak LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
  END IF;
END
$$;
ALTER ROLE keycloak WITH LOGIN PASSWORD :'kc_password';
SELECT 'CREATE DATABASE keycloak OWNER keycloak' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'keycloak')
\gexec
REVOKE CONNECT ON DATABASE keycloak FROM PUBLIC;
EOSQL
