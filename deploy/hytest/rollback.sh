#!/usr/bin/env bash
# 그룹웨어 hytest 되돌리기: sudo bash rollback.sh
# - 이전 릴리스($APP.prev)가 있으면 그것으로 다시 띄우고, 없으면(첫 배포) hy-gw 컨테이너만 내린다.
# - DB 볼륨(gw-pgdata)과 비밀값은 지우지 않는다. 스키마가 바뀐 배포였다면 deploy.sh가 남긴 백업으로 복구한다.
set -euo pipefail

OWNER=hy0000
APP=/home/$OWNER/projects/hy-gw
SECRETS=/home/$OWNER/projects/hy-gw-secrets
compose() {
  local sso=(); [ -f "$1/deploy/hytest/docker-compose.portal-sso.yml" ] && sso=(-f "$1/deploy/hytest/docker-compose.portal-sso.yml")
  docker compose -p hy-gw --env-file "$SECRETS/.env" -f "$1/infra/docker-compose.yml" -f "$1/deploy/hytest/docker-compose.hytest.yml" "${sso[@]}" "${@:2}"
}

[ "$(id -u)" -eq 0 ] || { echo "sudo로 실행하세요." >&2; exit 1; }

[ -d "$APP" ] && compose "$APP" down
if [ -d "$APP.prev" ]; then
  mv "$APP" "$APP.failed-$(date -u +%Y%m%d-%H%M%S)"
  mv "$APP.prev" "$APP"
  compose "$APP" up -d --build
  echo "이전 릴리스로 되돌렸습니다."
else
  echo "이전 릴리스가 없어 hy-gw 컨테이너만 내렸습니다 (볼륨 유지)."
fi
ss -ltn '( sport = :9443 )'
