#!/usr/bin/env bash
# ERP 직원·부서 → 그룹웨어 동기화 (root: systemd hy-gw-erp-sync.timer, 수동 sudo 실행 가능)
#   sudo hy-gw-erp-sync --dry-run   # 반영하지 않고 바뀔 건수만 본다 (트랜잭션 ROLLBACK)
#   sudo hy-gw-erp-sync             # 반영 (COMMIT)
# - ERP 조회는 hy0000 으로만 한다 (hy-erp-live-query 소켓은 hy0000 전용, 읽기 전용 서비스 계정).
# - 스냅샷에 이름이 들어 있어 임시 파일(0600)로만 두고 끝나면 지운다. 로그에는 건수만 남는다.
# - 반영은 gw_sync_erp_directory() 한 번 = 한 트랜잭션. 실패하면 아무것도 바뀌지 않는다.
set -euo pipefail

OWNER=${SYNC_OWNER:-hy0000}
APP=${GW_APP_DIR:-/home/$OWNER/projects/hy-gw}
EXPORTER="$APP/deploy/hytest/erp-sync/erp_directory_export.py"
END=COMMIT
[ "${1:-}" = "--dry-run" ] && END=ROLLBACK

umask 077
snap=$(mktemp)
trap 'rm -f "$snap"' EXIT
[ -n "$(docker ps -q --filter 'name=^gw-postgres$')" ] || { echo "gw-postgres 가 실행 중이 아닙니다." >&2; exit 1; }

echo "ERP 조회 ($END)"
runuser -u "$OWNER" -- python3 "$EXPORTER" > "$snap"
python3 -c 'import json,sys; json.load(open(sys.argv[1]))' "$snap"   # 잘린 JSON 이면 여기서 멈춘다

# base64 로 넘겨 이름·따옴표가 SQL 로 해석될 여지를 없앤다
{
  echo "BEGIN;"
  echo "SELECT gw_sync_erp_directory(convert_from(decode('$(base64 -w0 "$snap")', 'base64'), 'UTF8')::jsonb);"
  echo "$END;"
} | docker exec -i gw-postgres psql -U gw_owner -d groupware -v ON_ERROR_STOP=1 -qAt
