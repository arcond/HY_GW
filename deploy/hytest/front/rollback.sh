#!/usr/bin/env bash
# 8443 입구 되돌리기: nginx 를 멈추고 설정을 지운 뒤, 포털 uvicorn 이 다시 8443(TLS)을 직접 맡는다.
# 실행: sudo bash rollback.sh   (nginx 패키지는 남긴다. 그룹웨어 /gw 배포는 그대로라 그룹웨어는 다시 9443 배포 전까지 열리지 않는다)
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "sudo로 실행하세요." >&2; exit 1; }
systemctl stop nginx 2>/dev/null || true
systemctl disable nginx >/dev/null 2>&1 || true
rm -f /etc/nginx/conf.d/hy-portal-front.conf /etc/nginx/hy-portal/gw-proxy.conf
rm -f /etc/systemd/system/hy-portal-8443.service.d/front.conf
rmdir /etc/systemd/system/hy-portal-8443.service.d 2>/dev/null || true
systemctl daemon-reload
systemctl restart hy-portal-8443.service
sleep 3
echo "8443 포털(직접 TLS): $(curl -sk -o /dev/null -w '%{http_code}' https://192.168.7.200:8443/api/auth-status)"
