#!/usr/bin/env bash
# hy-gw 9443 TLS 인증서 발급·자동 갱신 (root로 실행: deploy.sh, systemd 타이머 hy-gw-tls-renew.timer)
# - 192.168.7.200 은 사설 주소라 공인 CA(Let's Encrypt 등)가 발급할 수 없다. 대신 이 서버의 사설 CA가 발급한다.
# - CA는 이름 제약으로 192.168.7.200 하나에만 유효하다 (PC에 신뢰 등록해도 다른 사이트 인증서를 만들 수 없음).
# - 서버 인증서는 90일, 만료 30일 전부터 다시 발급하고 nginx(gw-web)를 reload 한다.
set -euo pipefail

OWNER=hy0000
IP=192.168.7.200
SECRETS=/home/$OWNER/projects/hy-gw-secrets
CA=$SECRETS/ca
TLS=$SECRETS/tls
PUBLIC_CA=/home/$OWNER/projects/hy-gw-ca.crt
umask 077

[ "$(id -u)" -eq 0 ] || { echo "sudo로 실행하세요." >&2; exit 1; }
install -d -m 700 -o "$OWNER" -g "$OWNER" "$SECRETS" "$CA" "$TLS"

if [ ! -f "$CA/ca.key" ]; then
  openssl ecparam -name prime256v1 -genkey -noout -out "$CA/ca.key"
  openssl req -x509 -new -key "$CA/ca.key" -sha256 -days 3650 -subj "/CN=HY GW hytest Private CA" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -addext "nameConstraints=critical,permitted;IP:$IP/255.255.255.255,permitted;DNS:hy-gw.invalid" \
    -out "$CA/ca.crt"
  chown "$OWNER:$OWNER" "$CA/ca.key" "$CA/ca.crt"
  echo "새 사설 CA 생성 (10년)"
fi
install -m 644 -o "$OWNER" -g "$OWNER" "$CA/ca.crt" "$PUBLIC_CA"

crt=$TLS/server.crt
if [ -f "$crt" ] && openssl verify -CAfile "$CA/ca.crt" "$crt" >/dev/null 2>&1 \
   && openssl x509 -in "$crt" -noout -checkend $((30 * 86400)) >/dev/null; then
  echo "갱신 불필요: $(openssl x509 -in "$crt" -noout -enddate)"
else
  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  openssl ecparam -name prime256v1 -genkey -noout -out "$tmp/server.key"
  # CN을 넣지 않는다: IP 모양 CN도 DNS 이름으로 검사돼 CA의 DNS 이름 제약에 걸린다 (브라우저는 SAN만 본다)
  openssl req -new -key "$tmp/server.key" -subj "/O=HY GW hytest" -out "$tmp/server.csr"
  printf 'subjectAltName=IP:%s\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=serverAuth\n' "$IP" > "$tmp/ext"
  openssl x509 -req -in "$tmp/server.csr" -CA "$CA/ca.crt" -CAkey "$CA/ca.key" -set_serial "0x$(openssl rand -hex 16)" \
    -days 90 -sha256 -extfile "$tmp/ext" -out "$tmp/server.crt" 2>/dev/null
  install -m 600 -o "$OWNER" -g "$OWNER" "$tmp/server.key" "$TLS/server.key"
  install -m 600 -o "$OWNER" -g "$OWNER" "$tmp/server.crt" "$crt"
  echo "서버 인증서 발급: $(openssl x509 -in "$crt" -noout -enddate)"
  if [ -n "$(docker ps -q --filter name='^gw-web$' 2>/dev/null)" ]; then
    docker exec gw-web nginx -s reload && echo "nginx reload"
  fi
  # 8443 입구(호스트 nginx, front/)도 같은 인증서를 쓴다
  if systemctl is-active --quiet nginx 2>/dev/null; then
    systemctl reload nginx && echo "8443 입구 nginx reload"
  fi
fi
echo "CA 지문(SHA256): $(openssl x509 -in "$CA/ca.crt" -noout -fingerprint -sha256 | cut -d= -f2)"
