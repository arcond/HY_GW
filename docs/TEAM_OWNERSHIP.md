# 그룹웨어 두 팀 공동 개발: 담당 범위와 연동 약속

**상태** 초안 (2026-12-08) · 팀 이름·담당자 칸(`TBD`)은 두 팀이 합의해 채운다.
**저장소** `arcond/HY_GW` · 기준 브랜치 `main` · 시험 서버 hytest 9443 하나 (8443 `/gw/`로 사용)

이 문서는 두 팀이 같은 저장소·같은 서버를 쓰면서 서로의 작업을 깨지 않도록 정한 규칙이다. 진행 기록은 계속 `docs/HANDOFF_20261203.md`에 쓴다.

---

## 1. 담당 범위

백엔드는 `services/local-e2e-runtime` 하나다(옛 layer1~3 서비스는 `archive/`에 보관만, 빌드 안 함). 그래서 서비스 단위가 아니라 **업무 영역(패키지·화면) 단위**로 나눈다.

| 영역 | 백엔드 | 프론트 (`frontend/portal-web/src`) | DB (`infra/db`) | 담당 팀 |
|---|---|---|---|---|
| 전자결재 | `runtime/approval/` | `pages/ApprovalPage.tsx`, `components/ApprovalLineDialog.tsx`·`FormDesigner.tsx`·`FormFields.tsx`·`FormPickerDialog.tsx`·`RichTextEditor.tsx` | 02, 09, 10, 12, 13, 15, 17 | TBD |
| 게시판 | `runtime/board/` | `pages/BoardPage.tsx` | 03, 08 | TBD |
| 메일 | `runtime/mail/`, `common/NotificationMailer.java` | `pages/MailPage.tsx` | — | TBD |
| 조직도·대시보드 | `runtime/portal/` | `pages/DashboardPage.tsx`, `components/OrgChartDialog.tsx` | 11, 16 | TBD |
| 관리자 콘솔 | `runtime/audit/` | `pages/AdminPage.tsx` | — | TBD |

**공동 영역** (한 팀이 소유하고, 다른 팀은 PR로 요청만 한다 → 2절):

| 공동 영역 | 파일 | 소유 팀 |
|---|---|---|
| 권한·보안 라이브러리 | `libs/common-authz/**`, `runtime/common/**`(`SecurityLevels`, `ResourceAuthorizer`, `DbAuditAndRlsSupport` 등), `runtime/security/`, `runtime/config/DevCorsConfig.java` | TBD |
| DB 기반·권한·RLS | `infra/db/01`·`04`~`07`·`14`, 새 테이블의 `GRANT`·RLS 정책 | TBD |
| 배포·인프라 | `deploy/hytest/**`(`deploy.sh`, `rollback.sh`, compose, nginx, `erp-sync/`), `infra/keycloak*`, `.github/workflows/ci.yml` | TBD |
| SSO·Keycloak realm | `deploy/hytest/docker-compose.portal-sso.yml`, `keycloak-portal-idp.py`, realm 파일 | TBD (포털 쪽은 `arcond/HY_PORTAL` 담당과 함께) |
| 프론트 공통 | `api/bffClient.ts`, `context/GroupwareContext.tsx`, `styles/portal.css`, `main.tsx` | TBD |

- 담당 팀이 아닌 영역을 고쳐야 하면 PR 리뷰어로 담당 팀을 넣는다. 공동 영역은 소유 팀 승인 없이 머지하지 않는다.
- 이 표를 정하면 `.github/CODEOWNERS`로 옮겨 GitHub가 리뷰어를 자동 지정하게 한다(브랜치 보호에서 "Code owner 리뷰 필수"를 켜야 실제로 막힌다).

## 2. 깨지기 쉬운 연동 약속

아래 값은 바꿔도 컴파일·단위 테스트가 실패하지 않고 **운영 화면에서만** 깨진다. 바꾸려면 PR 설명에 "연동 변경"이라고 쓰고 두 팀 모두 리뷰한다.

### 2-1. 로그인 (포털 OIDC → Keycloak → BFF)
- 신원은 **포털의 ERP 계정 하나**다. `preferred_username` = ERP 사번, ERP 비밀번호는 그룹웨어에 오지 않는다. 그룹웨어 자체 비밀번호 계정을 만들지 않는다(hytest realm 사용자 0명, IdP는 `portal` 하나).
- 포털 클라이언트 `hy-groupware`의 redirect URI는 Keycloak 브로커 주소와 **문자 그대로** 같아야 한다. realm 이름(`global-groupware`), `/gw/` 경로, 공개 주소(`GROUPWARE_PUBLIC_BASE_URL`)를 바꾸면 포털 쪽도 같이 바꿔야 한다.
- 클라이언트 비밀값은 그룹웨어 배포가 `hy-gw-secrets/portal-oidc-client-secret`에 만들고 포털이 읽는다. 파일이 없으면 SSO가 꺼진다.
- 포털 로그인·로그아웃이 `/gw/`·`/gw/auth/realms/global-groupware/` 쿠키를 지운다. 쿠키 이름·경로를 바꾸면 포털 `portal_access/oidc.py`의 `clear_groupware_cookies`와 redirect URI도 바꾼다.
- 로그아웃 뒤 이동 주소는 포털 `/portal`(서버 설정). 그룹웨어 화면에서 `/gw/`로 돌려보내면 SSO로 바로 다시 로그인된다.

### 2-2. 주소·보안 판정
- 사내망 판정은 `GROUPWARE_INTERNAL_NETWORKS`(hytest 기본 `127.0.0.1,192.168.0.0/16`)와 `ClientNetworkResolver`가 한다. 대외비 본문·첨부·댓글·내려받기가 여기에 달려 있다. forwarded 헤더 신뢰(`forward-headers-strategy`)를 켜면 판정이 바뀌므로 켜지 않는다.
- CORS는 공개 주소(`frontend-url`) 출처만 허용한다(`DevCorsConfig`). 바꾸면 8443 경유 브라우저 쓰기(상신·로그아웃 등)가 전부 403이 될 수 있다. curl E2E는 `Origin`을 안 보내 이 문제를 못 잡는다.
- gw-web nginx: 앱 진입 `no-cache`, `/assets/` `immutable`. 바꾸면 배포 뒤 사용자가 옛 화면을 계속 본다.

### 2-3. 데이터
- 사용자 키 = ERP 사번. 로그인·결재선은 ERP 동기화(`11`, `hy-gw-erp-sync.timer` 매일 12:50 KST)만 쓴다. 조직도 표시는 CSV 명부(`16`)를 쓰고, CSV는 개인정보라 저장소에 넣지 않는다.
- 결재 문서는 저장 시점 항목 정의(`fieldDefs`)를 함께 저장한다. 양식 구조를 바꾸는 쪽은 옛 문서가 열리는지 확인한다.
- BFF API(`/bff/v1/**`)의 응답 필드를 지우거나 이름을 바꾸면 화면이 깨진다. 필드는 더하기만 하고, 지울 때는 사용하는 화면의 담당 팀과 같은 PR에서 고친다.

## 3. DB 스크립트 규칙

`infra/db` 파일은 번호 순서로 쌓이고, 새 스크립트는 `deploy/hytest/deploy.sh` 7b 단계 목록에도 **직접 추가해야** 서버에 적용된다(목록이 코드에 박혀 있다).

- 번호 충돌: 두 팀이 같은 날 `18_…`을 만들 수 있다. 새 번호는 PR을 열 때 이 문서 아래 "DB 번호 대장"에 먼저 적어 예약한다.
- 다시 실행해도 안전해야 한다(`IF NOT EXISTS`, `CREATE OR REPLACE` 등). 7b는 배포 때마다 같은 파일을 다시 돈다.
- 새 테이블은 앱 계정 `GRANT`와 RLS(FORCE)를 같은 스크립트에 넣고, 공동 영역(DB 권한·RLS) 소유 팀이 리뷰한다.
- `deploy.sh` 7b 목록 수정은 배포 담당이 리뷰한다.

### DB 번호 대장
| 번호 | 파일 | 팀 | PR |
|---|---|---|---|
| 17 | `17_approval_comments.sql` | (기존) | #50 |
| 18 | `18_approval_core.sql` | 결재 (S01) | (예정) |
| 19 | `19_approval_form_versions.sql` | 결재 (S02) | (예정) |
| 20 | `20_approval_doc_meta.sql` | 결재 (S03.1) | (예정) |
| 21 | `21_approval_form_admin.sql` | 결재 (S04) | (예정) |
| 22 | | | |

## 4. 브랜치·PR·CI

- `main`에 직접 푸시하지 않는다. 브랜치 이름에 영역을 넣는다: `feat/approval-…`, `fix/board-…`, `infra/…`.
- 머지 조건: CI 4잡(backend·erp-sync·frontend·hytest-e2e) 통과 + 담당 팀 리뷰. 공동 영역을 건드리면 소유 팀 리뷰도 필요하다.
- 보안 회귀 테스트(`SecurityRegressionIT`, `ApprovalLineEditorIT`)의 `@Order` 번호는 새 확인을 기존 최대 번호 뒤에 붙이고, 두 팀이 같은 번호를 쓰면 리베이스할 때 다시 매긴다.
- 화면 변경은 CI가 API만 확인하는 경우가 많다(#41처럼 화면이 필드를 빼먹어도 CI는 통과). 화면 PR은 8443 `/gw/`에서 직접 눌러 본 결과를 PR에 적는다.

## 5. 배포

시험 서버는 hytest 9443 **한 곳**이고, 배포는 `main` 전체를 한 번에 올린다. 팀별 배포는 없다.

- **배포 담당 1명**(TBD)만 스테이징 묶음(`git -c core.autocrlf=false archive` + `MANIFEST.sha256` + `deploy.sh`·`rollback.sh`)을 `~/deploy-staging/`에 올린다. 적용(sudo)은 서버 관리자가 한다.
- 배포는 머지된 `main` 커밋 기준이다. 다른 팀의 머지가 함께 올라가므로, 배포 담당은 직전 배포 뒤 머지된 PR 목록을 두 팀에 알리고 올린다.
- 배포 창: TBD (예: 매일 1회, 업무 시간 밖). 급한 수정은 두 팀에 알린 뒤 언제든.
- 되돌리기: `rollback.sh`가 `hy-gw.prev`로 돌린다. 한 팀 기능만 되돌릴 수는 없으므로, 되돌린 뒤 문제 PR을 `main`에서 revert하고 다시 배포한다.
- 8443 포털(`arcond/HY_PORTAL`)과 8000 포털은 이 배포에서 건드리지 않는다. 포털 변경이 함께 필요하면 저장소별로 따로 커밋·스테이징한다.

## 6. 기록

- `docs/HANDOFF_20261203.md` 하나를 계속 쓴다. 각 PR이 자기 항목(번호·머지 커밋·적용 시각·확인한 것·확인 안 한 것)을 맨 위 갱신 절에 더한다.
- 두 팀이 같은 절을 동시에 고치면 충돌이 나므로, handoff PR은 머지 직전에 `main`으로 리베이스한다.
- 개인정보(직원 CSV, 이메일·전화)와 비밀값은 문서·PR·로그에 쓰지 않는다. 건수만 적는다.

## 7. 정할 것 (두 팀 합의)

- [ ] 1절 표의 담당 팀 칸
- [ ] 공동 영역 소유 팀과 배포 담당
- [ ] 배포 창
- [ ] `CODEOWNERS` 추가와 브랜치 보호 "Code owner 리뷰 필수" 켜기
- [ ] 연락 채널 (연동 변경·배포 공지를 어디에 올릴지)
