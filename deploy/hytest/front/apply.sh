#!/usr/bin/env bash
# 8443 입구 전환: 호스트 nginx 가 8443(TLS)을 맡고, 포털 uvicorn 은 127.0.0.1:18443 으로 옮긴다.
# 실행: sudo bash apply.sh   (스테이징 폴더 안의 MANIFEST.sha256 로 이 폴더 파일을 먼저 확인)
# - hy-portal-8443 은 systemd 드롭인(ExecStart 교체)으로만 바꾼다. 유닛 파일 원본은 그대로 → rollback.sh 가 드롭인만 지운다.
# - 8000 포털과 다른 hy-* 유닛은 건드리지 않는다. 전환 중 8443 이 수 초 끊긴다(로그인 세션은 DB에 있어 유지).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
IP=192.168.7.200
OWNER=hy0000
TLS=/home/$OWNER/projects/hy-gw-secrets/tls
CA=/home/$OWNER/projects/hy-gw-ca.crt
DROPIN=/etc/systemd/system/hy-portal-8443.service.d/front.conf
PY=/home/$OWNER/projects/ai-dashboard/pricecheck-dev/.venv/bin/python
[ "$(id -u)" -eq 0 ] || { echo "sudo로 실행하세요." >&2; exit 1; }

echo "== 1. 파일·전제 확인"
[ -f "$HERE/MANIFEST.sha256" ] && (cd "$HERE" && sha256sum -c MANIFEST.sha256)
[ -f "$TLS/server.crt" ] && [ -f "$TLS/server.key" ] || { echo "사설 CA 서버 인증서가 없습니다 ($TLS). 그룹웨어 deploy.sh 를 먼저 실행하세요." >&2; exit 1; }
for p in 18443 8444; do
  ! ss -ltn "( sport = :$p )" | grep -q LISTEN || { echo "포트 $p 를 이미 쓰고 있습니다. 중단합니다." >&2; exit 1; }
done
systemctl cat hy-portal-8443.service >/dev/null

echo "== 2. nginx 설치 (기본 사이트 80번은 끈다)"
if ! command -v nginx >/dev/null; then
  DEBIAN_FRONTEND=noninteractive apt-get install -y nginx >/dev/null
fi
rm -f /etc/nginx/sites-enabled/default
install -d -m 755 /etc/nginx/hy-portal
install -m 644 "$HERE/gw-proxy.conf" /etc/nginx/hy-portal/gw-proxy.conf
install -m 644 "$HERE/hy-portal-front.conf" /etc/nginx/conf.d/hy-portal-front.conf
nginx -t

echo "== 3. 포털 uvicorn 을 127.0.0.1:18443 (TLS 없이, 입구 nginx 의 X-Forwarded-* 만 신뢰)"
install -d -m 755 "$(dirname "$DROPIN")"
cat > "$DROPIN" <<UNIT
[Service]
ExecStart=
ExecStart=$PY -m uvicorn portal_access.https_preview:app --host 127.0.0.1 --port 18443 --proxy-headers --forwarded-allow-ips 127.0.0.1 --no-access-log
UNIT
systemctl daemon-reload
systemctl restart hy-portal-8443.service
for _ in $(seq 1 30); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://127.0.0.1:18443/api/auth-status || true)" = 200 ] && break
  sleep 1
done

echo "== 4. nginx 시작 (8443)"
systemctl enable nginx >/dev/null 2>&1
systemctl restart nginx
sleep 1

echo "== 5. 확인"
U=https://$IP:8443
code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 --cacert "$CA" "$@" || true; }
echo "  포털 auth-status (사설 CA 검증): $(code "$U/api/auth-status") (200 기대)"
echo "  /docs: $(code "$U/docs") (404 기대)"
echo "  /gw/ 비로그인: $(code "$U/gw/") (302 → /login 기대)"
echo "  /gw/api 게이트 직접: $(code "$U/api/gw-access") (401 기대)"
echo "  점검 입구 /gw/bff/v1/health: $(code --connect-to "$IP:8443:127.0.0.1:8444" "$U/gw/bff/v1/health") (그룹웨어가 /gw 로 배포된 뒤 200)"
echo "  80번 리스너: $(ss -ltn '( sport = :80 )' | grep -c LISTEN) (0 기대)  8000 리스너: $(ss -ltn '( sport = :8000 )' | grep -c LISTEN)"
systemctl is-active hy-portal-8443.service nginx
echo "완료. 되돌리기: sudo bash $HERE/rollback.sh"
