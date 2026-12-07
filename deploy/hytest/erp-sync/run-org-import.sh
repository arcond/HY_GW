#!/usr/bin/env bash
# 조직도 CSV → 그룹웨어 조직도 명부 (infra/db/16_org_directory.sql, 조직도의 기준). 사용자가 sudo 로 실행한다.
# - 가져오는 순간 ERP 에 있는 직원을 "기존"으로 기록한다. 그 뒤 ERP 동기화로 새로 생긴 직원만 조직도에 더해진다.
#   sudo bash ~/projects/hy-gw/deploy/hytest/erp-sync/run-org-import.sh <부서.csv> <구성원.csv> [--dry-run]
# - CSV 에 개인정보(이름·연락처)가 있어 변환 결과는 임시 파일(0600)로만 두고 끝나면 지운다. 출력은 건수뿐이다.
# - 반영은 gw_import_org_directory() 한 번 = 한 트랜잭션. 실패하면 아무것도 바뀌지 않는다. 다시 실행하면 통째로 바뀐다.
set -euo pipefail

[ $# -ge 2 ] || { echo "사용법: $0 <부서.csv> <구성원.csv> [--dry-run]" >&2; exit 2; }
END=COMMIT
[ "${3:-}" = "--dry-run" ] && END=ROLLBACK

umask 077
snap=$(mktemp)
trap 'rm -f "$snap"' EXIT
[ -n "$(docker ps -q --filter 'name=^gw-postgres$')" ] || { echo "gw-postgres 가 실행 중이 아닙니다." >&2; exit 1; }

echo "조직도 CSV 변환 ($END)"
python3 "$(dirname "$0")/org_csv_import.py" "$1" "$2" > "$snap"

# base64 로 넘겨 이름·따옴표가 SQL 로 해석될 여지를 없앤다
{
  echo "BEGIN;"
  echo "SELECT gw_import_org_directory(convert_from(decode('$(base64 -w0 "$snap")', 'base64'), 'UTF8')::jsonb);"
  echo "$END;"
} | docker exec -i gw-postgres psql -U gw_owner -d groupware -v ON_ERROR_STOP=1 -qAt
