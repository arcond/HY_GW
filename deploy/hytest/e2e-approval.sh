#!/usr/bin/env bash
# 전자결재 E2E (배포 환경 API 대상): bash e2e-approval.sh
#   hytest 기본값: https://192.168.7.200:9443, 데모 비밀번호는 hy-gw-secrets/.env 에서 실행 중에만 읽는다 (출력하지 않음)
#   로컬: GW_E2E_URL=http://localhost:5173 GW_E2E_ENV=infra/.env bash deploy/hytest/e2e-approval.sh
# 흐름: staff.kr 임시 저장(긴급·열람자 ceo.kr) → 첨부 → 상신 → admin.kr 승인 → 문서함·PDF·첨부·열람자·타 법인 차단 확인
# 남기는 것: 휴가 신청서 1건과 첨부 1개 (지우지 않는다)
# hytest 에는 데모 계정이 없다(2026-12-04, 포털 ERP 로그인만). 그래서 hytest 에서는 로그인 단계에서 실패하고, 같은 흐름은 CI hytest-e2e 가 검증한다.
set -uo pipefail

U=${GW_E2E_URL:-https://192.168.7.200:8443/gw}
# 8443 /gw/ 는 포털 관리자 게이트 뒤에 있다. 서버 안에서는 게이트 없는 점검 입구(127.0.0.1:8444)로 연결한다 (주소·쿠키는 그대로)
CONNECT_TO=${GW_E2E_CONNECT_TO-192.168.7.200:8443:127.0.0.1:8444}
ENVF=${GW_E2E_ENV:-/home/hy0000/projects/hy-gw-secrets/.env}
PW=$(grep -m1 '^GW_DEMO_USER_PASSWORD=' "$ENVF" | cut -d= -f2- | tr -d '\r')
[ -n "$PW" ] || { echo "데모 비밀번호를 $ENVF 에서 찾지 못했습니다." >&2; exit 2; }
PY=$(command -v python3 || command -v python)
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
# 모든 curl 호출에 연결 대상을 적용 (curl 은 $CURL_HOME/.curlrc 를 읽는다)
if [ -n "$CONNECT_TO" ]; then printf 'connect-to = "%s"\n' "$CONNECT_TO" > "$W/.curlrc"; export CURL_HOME="$W"; fi
pass=0; fail=0

check() { if [ "$2" = "$3" ]; then echo "PASS  $1"; pass=$((pass+1)); else echo "FAIL  $1 (기대 $2, 실제 ${3:-없음})"; fail=$((fail+1)); fi; }
js() { "$PY" -c "import json,sys,re; d=json.load(sys.stdin); print($1)" 2>/dev/null; }
tok() { awk '$6=="XSRF-TOKEN"{print $7}' "$W/$1.jar"; }
# call 사용자 메서드 경로 [JSON] → 본문 출력
call() {
  if [ $# -ge 4 ]; then
    curl -sk -c "$W/$1.jar" -b "$W/$1.jar" -X "$2" -H "X-XSRF-TOKEN: $(tok "$1")" -H "Content-Type: application/json" --data "$4" "$U$3"
  else
    curl -sk -c "$W/$1.jar" -b "$W/$1.jar" -X "$2" -H "X-XSRF-TOKEN: $(tok "$1")" "$U$3"
  fi
}
# status 사용자 메서드 경로 [JSON] → HTTP 코드 (본문은 $W/out)
status() {
  if [ $# -ge 4 ]; then
    curl -sk -o "$W/out" -w '%{http_code}' -c "$W/$1.jar" -b "$W/$1.jar" -X "$2" -H "X-XSRF-TOKEN: $(tok "$1")" -H "Content-Type: application/json" --data "$4" "$U$3"
  else
    curl -sk -o "$W/out" -w '%{http_code}' -c "$W/$1.jar" -b "$W/$1.jar" -X "$2" -H "X-XSRF-TOKEN: $(tok "$1")" "$U$3"
  fi
}
login() {
  local jar="$W/$1.jar" action
  touch "$jar"
  action=$(curl -sk -c "$jar" -b "$jar" -L "$U/oauth2/authorization/keycloak?direct=1" | "$PY" -c '
import sys, re, html
s = sys.stdin.read()
f = re.search(r"<form[^>]*kc-form-login[^>]*>", s)
a = re.search(r"action=\"([^\"]+)\"", f.group(0)) if f else None
print(html.unescape(a.group(1)) if a else "")')
  [ -n "$action" ] || { check "$1 로그인 폼" "있음" "없음"; return; }
  printf %s "$PW" | curl -sk -c "$jar" -b "$jar" -L -o /dev/null \
    --data-urlencode "username=$1" --data-urlencode "password@-" --data "credentialId=" "$action"
  check "$1 로그인" "$1" "$(call "$1" GET /bff/v1/me | js 'd["userId"]')"
}
inbox() { call "$1" GET "/bff/v1/approvals/documents?box=$2" | js "next((str(x['$3']) for x in d if x['doc_id']==$DOC), 'missing')"; }
blocked() { [ "$1" != 200 ] && echo "차단" || echo "열림($1)"; }

echo "== 대상 $U"
for u in staff.kr admin.kr ceo.kr staff.vn; do login "$u"; done

FORM=$(call staff.kr GET /bff/v1/approvals/forms | js 'next(f["form_id"] for f in d if f["form_code"]=="LEAVE_REQ")')
T="E2E-$(date -u +%Y%m%d%H%M%S)"
draft() { echo "{\"formId\":$FORM,\"title\":\"$T\",\"content\":\"9443 E2E\",\"urgent\":true,\"viewerUserIds\":[\"ceo.kr\"],\"saveAsDraft\":$1}"; }

echo "== 임시 저장 · 첨부 · 상신 (staff.kr)"
R=$(call staff.kr POST /bff/v1/approvals/documents "$(draft true)")
DOC=$(echo "$R" | js 'd["docId"]'); DOC=${DOC:-0}
check "임시 저장 상태" DRAFT "$(echo "$R" | js 'd["status"]')"
check "임시 저장 문서번호 없음" None "$(echo "$R" | js 'd["docNo"]')"
check "임시 저장함 표시" DRAFT "$(inbox staff.kr TEMP status)"
printf 'e2e attachment %s\n' "$T" > "$W/e2e.txt"
FILE=$(curl -sk -c "$W/staff.kr.jar" -b "$W/staff.kr.jar" -H "X-XSRF-TOKEN: $(tok staff.kr)" \
  -F "file=@$W/e2e.txt;filename=e2e-note.txt" "$U/bff/v1/approvals/documents/$DOC/attachments" | js 'd["fileId"]')
check "첨부 업로드" yes "$([ -n "$FILE" ] && echo yes)"
R=$(call staff.kr PUT "/bff/v1/approvals/documents/$DOC" "$(draft false)")
check "상신 상태" IN_PROGRESS "$(echo "$R" | js 'd["status"]')"
check "문서번호 형식 KR-연도-6자리" True "$(echo "$R" | js 'bool(re.fullmatch(r"KR-\d{4}-\d{6}", d["docNo"] or ""))')"
check "상신 뒤 첨부 삭제 거부" 409 "$(status staff.kr DELETE "/bff/v1/approvals/attachments/$FILE")"

echo "== 승인 전 열람자(ceo.kr)"
check "열람자 PDF 승인 전 차단" 403 "$(status ceo.kr GET "/bff/v1/approvals/documents/$DOC/pdf")"
check "열람자 첨부 승인 전 차단" 403 "$(status ceo.kr GET "/bff/v1/approvals/attachments/$FILE")"

echo "== 결재 (admin.kr)"
check "결재 대기함 표시" IN_PROGRESS "$(inbox admin.kr TODO status)"
check "긴급 표시" True "$(inbox admin.kr TODO is_urgent)"
check "승인 처리" 200 "$(status admin.kr POST "/bff/v1/approvals/documents/$DOC/decision" '{"decisionType":"APPROVE","comment":"e2e ok"}')"

echo "== 승인 뒤 확인"
check "기안함 상태 APPROVED" APPROVED "$(inbox staff.kr DRAFTED status)"
check "기안자 PDF 내려받기" 200 "$(status staff.kr GET "/bff/v1/approvals/documents/$DOC/pdf")"
check "PDF 형식" %PDF "$(head -c 4 "$W/out")"
check "기안자 첨부 내려받기" 200 "$(status staff.kr GET "/bff/v1/approvals/attachments/$FILE")"
check "첨부 내용 일치" same "$(cmp -s "$W/out" "$W/e2e.txt" && echo same)"
check "열람자 문서함 표시" APPROVED "$(inbox ceo.kr REFERENCE status)"
check "열람자 PDF 승인 뒤 허용" 200 "$(status ceo.kr GET "/bff/v1/approvals/documents/$DOC/pdf")"
check "열람자 첨부 승인 뒤 허용" 200 "$(status ceo.kr GET "/bff/v1/approvals/attachments/$FILE")"
check "열람자 읽음 처리" 1 "$(call ceo.kr POST "/bff/v1/approvals/documents/$DOC/read" | js 'd["updated"]')"
check "부서 기안 완료함(같은 부서 admin.kr)" APPROVED "$(inbox admin.kr DEPT_DONE status)"
check "타 법인(staff.vn) PDF" 차단 "$(blocked "$(status staff.vn GET "/bff/v1/approvals/documents/$DOC/pdf")")"
check "타 법인(staff.vn) 첨부" 차단 "$(blocked "$(status staff.vn GET "/bff/v1/approvals/attachments/$FILE")")"

echo "== 결과: 통과 $pass, 실패 $fail (문서 $T, doc_id $DOC)"
[ "$fail" -eq 0 ]
