#!/usr/bin/env bash
# 그룹웨어(HY_GW) hytest 배포: sudo bash deploy.sh
# - 8000·8443 포털과 hy-* systemd 유닛은 건드리지 않는다. docker compose 프로젝트 hy-gw 만 다룬다.
# - 비밀값(.env)은 서버에서 처음 한 번 무작위로 만들고 출력하지 않는다.
set -euo pipefail

OWNER=hy0000
STAGE="$(cd "$(dirname "$0")" && pwd)"
APP=/home/$OWNER/projects/hy-gw
SECRETS=/home/$OWNER/projects/hy-gw-secrets
PUBLIC_IP=192.168.7.200
# 2단계: 8443 포털 아래 /gw/ 로 서비스한다. gw-web 은 루프백(127.0.0.1:9443)에만 열고 8443 입구 nginx(front/)가 앞에 선다.
PUBLIC_URL="https://$PUBLIC_IP:8443/gw"
BIND_ADDR=127.0.0.1:9443
BASE_PATH=/gw/
INTERNAL=https://127.0.0.1:9443
PORTAL_URL="https://$PUBLIC_IP:8443"
CA_CERT=/home/$OWNER/projects/hy-gw-ca.crt
as_owner() { sudo -u "$OWNER" -- "$@"; }
# 3단계 SSO 덧씌움 파일은 그 파일이 있는 릴리스에서만 쓴다 (교체 전 이전 릴리스로 백업할 때 포함)
compose() {
  local sso=(); [ -f "$APP/deploy/hytest/docker-compose.portal-sso.yml" ] && sso=(-f "$APP/deploy/hytest/docker-compose.portal-sso.yml")
  docker compose -p hy-gw --env-file "$SECRETS/.env" -f "$APP/infra/docker-compose.yml" -f "$APP/deploy/hytest/docker-compose.hytest.yml" "${sso[@]}" "$@"
}

[ "$(id -u)" -eq 0 ] || { echo "sudo로 실행하세요." >&2; exit 1; }

echo "== 1. 묶음 해시 확인"
(cd "$STAGE" && sha256sum -c MANIFEST.sha256)

echo "== 2. 충돌 확인 (9443 포트, gw-* 컨테이너 이름)"
if ss -ltn "( sport = :9443 )" | grep -q LISTEN && [ -z "$(docker ps -q --filter name='^gw-web$')" ]; then
  echo "9443을 다른 프로세스가 쓰고 있습니다. 중단합니다." >&2; exit 1
fi
foreign=$(docker ps -a --format '{{.Names}} {{.Label "com.docker.compose.project"}}' | awk '$1 ~ /^gw-/ && $2 != "hy-gw"')
[ -z "$foreign" ] || { echo "hy-gw 밖의 gw-* 컨테이너가 있습니다: $foreign" >&2; exit 1; }

echo "== 3. 비밀값·인증서 준비 ($SECRETS)"
as_owner mkdir -p "$SECRETS/tls" "$SECRETS/backups"
chmod 700 "$SECRETS"
if [ ! -f "$SECRETS/.env" ]; then
  as_owner bash -c 'umask 077; {
    for k in GW_DB_OWNER_PASSWORD GW_APP_DB_PASSWORD KEYCLOAK_ADMIN_PASSWORD KEYCLOAK_CLIENT_SECRET GW_DEMO_USER_PASSWORD; do
      echo "$k=$(openssl rand -hex 24)"; done
    echo "GW_TLS_DIR='"$SECRETS"'/tls"
  } > "'"$SECRETS"'/.env"'
  echo "새 .env 생성 (값은 출력하지 않음)"
fi
# 공개 주소·바인드·앱 경로는 매 배포 때 이 스크립트 값으로 맞춘다 (비밀값 줄은 건드리지 않음)
set_env() {
  if grep -q "^$1=" "$SECRETS/.env"; then sed -i "s#^$1=.*#$1=$2#" "$SECRETS/.env"; else echo "$1=$2" >> "$SECRETS/.env"; fi
}
# Keycloak 운영 모드(PostgreSQL) DB 비밀번호: 없으면 한 번 만든다 (출력하지 않음)
grep -q '^KEYCLOAK_DB_PASSWORD=' "$SECRETS/.env" || echo "KEYCLOAK_DB_PASSWORD=$(openssl rand -hex 24)" >> "$SECRETS/.env"
set_env GW_PUBLIC_URL "$PUBLIC_URL"
set_env GW_BIND_ADDR "$BIND_ADDR"
set_env GW_BASE_PATH "$BASE_PATH"
# 3단계 SSO: 포털 OIDC 클라이언트 비밀값 (처음 한 번 생성, 출력하지 않음). 포털은 이 파일을, Keycloak은 .env 값을 읽는다
if [ ! -s "$SECRETS/portal-oidc-client-secret" ]; then
  as_owner bash -c 'umask 077; openssl rand -hex 32 > "'"$SECRETS"'/portal-oidc-client-secret"'
  echo "새 포털 OIDC 클라이언트 비밀값 생성 (값은 출력하지 않음)"
fi
set_env PORTAL_OIDC_CLIENT_SECRET "$(cat "$SECRETS/portal-oidc-client-secret")"
set_env GW_PORTAL_URL "$PORTAL_URL"
set_env GW_CA_CERT "$CA_CERT"
chown "$OWNER:$OWNER" "$SECRETS/.env"; chmod 600 "$SECRETS/.env"
# TLS: 사설 CA 발급 + 매일 확인해 만료 30일 전 자동 갱신 (systemd 타이머)
install -m 755 -o root -g root "$STAGE/tls-renew.sh" /usr/local/sbin/hy-gw-tls-renew
cat > /etc/systemd/system/hy-gw-tls-renew.service <<'UNIT'
[Unit]
Description=hy-gw 9443 TLS certificate renewal
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hy-gw-tls-renew
UNIT
cat > /etc/systemd/system/hy-gw-tls-renew.timer <<'UNIT'
[Unit]
Description=Daily hy-gw 9443 TLS certificate check
[Timer]
OnBootSec=10min
OnCalendar=daily
Persistent=true
RandomizedDelaySec=30min
[Install]
WantedBy=timers.target
UNIT
# 일일 백업: DB(pg_dump -Fc) + 첨부 저장소, 14일 보관. 서버가 평일 낮에만 켜져 있어 12:40 KST, 꺼져 있었으면 켜진 뒤 보충 실행
install -m 755 -o root -g root "$STAGE/db-backup.sh" /usr/local/sbin/hy-gw-db-backup
cat > /etc/systemd/system/hy-gw-db-backup.service <<'UNIT'
[Unit]
Description=hy-gw 9443 daily DB and attachment backup
Requires=docker.service
After=docker.service
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hy-gw-db-backup
UNIT
cat > /etc/systemd/system/hy-gw-db-backup.timer <<'UNIT'
[Unit]
Description=Daily hy-gw 9443 backup
[Timer]
OnCalendar=*-*-* 12:40:00 Asia/Seoul
Persistent=true
[Install]
WantedBy=timers.target
UNIT
# ERP 직원·부서 동기화: 매일 12:50 KST (백업 뒤). 읽기 전용 ERP 조회 → gw_sync_erp_directory()
install -m 755 -o root -g root "$STAGE/erp-sync/run-erp-sync.sh" /usr/local/sbin/hy-gw-erp-sync
cat > /etc/systemd/system/hy-gw-erp-sync.service <<'UNIT'
[Unit]
Description=hy-gw ERP employee/department sync (read-only ERP)
Requires=docker.service
After=docker.service hy-erp-live-query.service
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hy-gw-erp-sync
UNIT
cat > /etc/systemd/system/hy-gw-erp-sync.timer <<'UNIT'
[Unit]
Description=Daily hy-gw ERP directory sync
[Timer]
OnCalendar=*-*-* 12:50:00 Asia/Seoul
Persistent=true
[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now hy-gw-tls-renew.timer hy-gw-db-backup.timer hy-gw-erp-sync.timer >/dev/null
/usr/local/sbin/hy-gw-tls-renew

echo "== 4. 기존 DB 백업 (있으면)"
if [ -d "$APP" ] && [ -n "$(compose ps -q postgres 2>/dev/null)" ]; then
  ts=$(date -u +%Y%m%d-%H%M%S)
  compose exec -T postgres pg_dump -U gw_owner -d groupware | gzip > "$SECRETS/backups/groupware-$ts.sql.gz"
  chown "$OWNER:$OWNER" "$SECRETS/backups/groupware-$ts.sql.gz"
  echo "백업: $SECRETS/backups/groupware-$ts.sql.gz"
fi

echo "== 5. 릴리스 교체 ($APP, 이전 본은 $APP.prev)"
if [ -d "$APP" ]; then rm -rf "$APP.prev"; mv "$APP" "$APP.prev"; fi
as_owner mkdir -p "$APP"
as_owner tar -xzf "$STAGE/hy-gw.tar.gz" -C "$APP"
as_owner mkdir -p "$APP/infra/keycloak-hytest"
# redirect URI를 공개 주소로 + 포털 OIDC IdP("portal") 추가. 내용이 바뀌면 GW_REALM_SHA 가 바뀌어 Keycloak을 다시 만든다
sed "s#http://localhost:5173#$PUBLIC_URL#g" "$APP/infra/keycloak/realm-groupware.json" \
  | python3 "$APP/deploy/hytest/keycloak-portal-idp.py" "$PORTAL_URL" \
  | as_owner tee "$APP/infra/keycloak-hytest/realm-groupware.json" >/dev/null
old_realm_sha=$(sed -n 's/^GW_REALM_SHA=//p' "$SECRETS/.env")
realm_sha=$(sha256sum "$APP/infra/keycloak-hytest/realm-groupware.json" | cut -c1-16)
set_env GW_REALM_SHA "$realm_sha"
chown "$OWNER:$OWNER" "$SECRETS/.env"; chmod 600 "$SECRETS/.env"

echo "== 6. 빌드·기동 (처음에는 이미지·의존성 내려받기로 수 분 걸림)"
# Keycloak 은 PostgreSQL(keycloak DB)에 저장한다: DB·계정을 먼저 만든다 (재실행 가능, 스크립트는 표준입력으로 넘김)
compose up -d --wait postgres
compose exec -T postgres sh < "$APP/infra/db/14_keycloak_db.sh"
# DB 에 realm 이 이미 있으면 기동 때 다시 가져오지 않으므로, realm 파일이 바뀐 배포에서만 덮어쓴다
# (Keycloak 사용자는 다음 포털 로그인 때 다시 만들어진다. 그룹웨어 사용자는 ERP 사번으로 이어지므로 영향 없음)
if [ "$old_realm_sha" != "$realm_sha" ]; then
  echo "realm 파일 변경: Keycloak realm 덮어쓰기"
  compose stop keycloak
  compose run --rm --no-deps keycloak import --dir /opt/keycloak/data/import --override true
fi
compose up -d --build --remove-orphans
# gw-web nginx는 backend·keycloak 주소를 시작할 때만 찾는다. 둘만 다시 만들어지면 옛 주소(서로 뒤바뀔 수 있음)로 보내므로 항상 재시작한다
compose restart web

echo "== 7. 상태 확인"
ok=""
for _ in $(seq 1 60); do
  oidc=$(curl -sk -o /dev/null -w '%{http_code}' "$INTERNAL/auth/realms/global-groupware/.well-known/openid-configuration" || true)
  health=$(curl -sk -o /dev/null -w '%{http_code}' "$INTERNAL/bff/v1/health" || true)
  if [ "$oidc" = 200 ] && [ "$health" = 200 ]; then ok=1; break; fi
  sleep 5
done
compose ps --format 'table {{.Name}}\t{{.Status}}'
[ -n "$ok" ] || { echo "상태 확인 실패 (oidc=$oidc health=$health). 로그: docker compose -p hy-gw logs --tail 100; 되돌리기: sudo bash $STAGE/rollback.sh" >&2; exit 1; }
echo "첫 화면: $(curl -sk -o /dev/null -w '%{http_code}' "$INTERNAL/")  비로그인 /bff/v1/me: $(curl -sk -o /dev/null -w '%{http_code}' "$INTERNAL/bff/v1/me") (401 기대)"
echo "관리 콘솔 차단: $(curl -sk -o /dev/null -w '%{http_code}' "$INTERNAL/auth/admin/") (403 기대)"
echo "9443 외부 리스너: $(ss -ltn "( sport = :9443 )" | grep -c "$PUBLIC_IP:9443") (0 기대: 루프백만)"
echo "8443 포털: $(curl -sk -o /dev/null -w '%{http_code}' "https://$PUBLIC_IP:8443/api/auth-status")  8000 리스너: $(ss -ltn '( sport = :8000 )' | grep -c LISTEN)"
echo "8443 /gw 경유(점검 입구 8444, 사설 CA 검증): $(curl -s -o /dev/null -w '%{http_code}' --cacert "/home/$OWNER/projects/hy-gw-ca.crt" --connect-to "$PUBLIC_IP:8443:127.0.0.1:8444" "$PUBLIC_URL/bff/v1/health") (입구 전환 뒤 200)"
# 3단계 SSO: Keycloak → 포털 8443 연결, 그룹웨어 로그인이 포털 인가로 가는지 (로그인은 하지 않음)
echo "Keycloak→포털 8443 연결: $(compose exec -T keycloak bash -c 'exec 3<>/dev/tcp/'"$PUBLIC_IP"'/8443 && echo 가능' 2>/dev/null || echo 불가)"
echo "포털 OIDC 서명키(jwks): $(curl -s -o /dev/null -w '%{http_code}' --cacert "$CA_CERT" "$PORTAL_URL/oidc/jwks") (200 기대: 포털 OIDC 배포 뒤)"
via8444=(-s --cacert "$CA_CERT" --connect-to "$PUBLIC_IP:8443:127.0.0.1:8444" -o /dev/null -w '%{redirect_url}')
kc_url=$(curl "${via8444[@]}" "$PUBLIC_URL/oauth2/authorization/keycloak" || true)
sso_url=$( [ -n "$kc_url" ] && curl "${via8444[@]}" "$kc_url" || true)
echo "그룹웨어 로그인 → ${sso_url%%\?*} ($PORTAL_URL/oidc/authorize 기대)"
systemctl list-timers hy-gw-tls-renew.timer hy-gw-db-backup.timer hy-gw-erp-sync.timer --no-pager | sed -n 1,4p
echo "== 7b. DB 추가 스키마(11~21, 재실행 가능) 적용 + 시험 실행(반영 안 함)"
for f in 11_erp_directory_sync.sql 12_personal_approval_lines.sql 13_approval_form_catalog.sql 15_approval_form_designer.sql 16_org_directory.sql 17_approval_comments.sql 18_approval_core.sql 19_approval_form_versions.sql 20_approval_doc_meta.sql 21_approval_form_admin.sql; do
  compose exec -T postgres psql -U gw_owner -d groupware -v ON_ERROR_STOP=1 -q < "$APP/infra/db/$f"
done
/usr/local/sbin/hy-gw-erp-sync --dry-run || echo "ERP 동기화 시험 실행 실패 (그룹웨어 배포는 정상). 확인: sudo hy-gw-erp-sync --dry-run" >&2
echo "== 8. 백업 1회 실행 (일일 백업 동작 확인)"
/usr/local/sbin/hy-gw-db-backup
echo "완료: $PUBLIC_URL  (PC 신뢰 등록용 CA: /home/$OWNER/projects/hy-gw-ca.crt)"
