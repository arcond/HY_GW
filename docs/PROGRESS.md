# 개발 진행 기록 (1채팅 = 1기능)

세션마다 요약표에 한 행을 추가하고, 아래에 세션 절을 하나 만든다. 배포 상세 기록은 `docs/HANDOFF_20261203.md`에 둔다.

## 요약표

| 세션 | 기능 | 상태 | PR / 커밋 | 회귀 IT (Security / LineEditor) | 비고 |
|---|---|---|---|---|---|
| S00 | 기반: 3중 보안(nginx·CIDR / `@RequireGroupwareAuthz`+`ResourceAuthorizer` / FORCE RLS `gw_app`), ERP 조직도 동기화, 결재 7종·결재선 편집·전결·대결(백엔드), 게시판(#53 댓글 보안 수정) | 완료 | ~#55 (`6729856`) | 39 / 12 | 9443 배포, `/gw/` 관리자 전용 |
| S01 | 결재 코어 확장 (`specs/S01_approval_core.md`) | 완료 | #57 (`ec2954b`) | 45 / 16 | 9443 배포·`/gw/` 확인 2026-12-08. KR GA_TEAM → 총무팀 매핑 완료 |
| S02 | 양식 엔진: 버전 관리·종이양식 JSON 렌더러 (`specs/S02_form_engine.md`) | 완료 | 브랜치 `feat/form-s02-engine` | 48 / 17 | 9443 배포·`/gw/` 확인 2026-12-08. v2 양식 실사용 확인은 S03에서 |
| S03 | 3단 Drag & Drop 노코드 디자이너 UI (`specs/S03_form_designer_ui.md`) | 완료 | PR #60 main 병합 (`d3a3516`) | 48 / 17 | 서버 변경 없음. 9443 배포·`/gw/` 확인 2026-12-08~09, 휴가신청서 v2 게시 |
| S04 | 양식 관리 리뉴얼·구 양식 HTML→JSON 변환 | 대기 | | | |
| S05–S24 | (정해지면 추가) | | | | |
| S25 | 전 직원 전환 (`/gw/` 관리자 게이트 해제, Mailpit → 실메일) | 대기 | | | |

상태 값: 대기 / 계획 승인 / 백엔드 완료 / 프론트 완료 / 완료 / 보류

## 세션 기록 템플릿

```markdown
## SXX — <기능 이름> (YYYY-MM-DD)
- 스펙: docs/specs/SXX_*.md
- Step 1 계획 승인: <날짜, 승인 내용 요약>
- DB: <새 스크립트 번호·테이블, RLS 방식(tenant_only/shared_global), deploy.sh 7b 반영 여부>
- 백엔드: <API 목록>
- 프론트: <화면>, npm run build 결과
- 테스트: SecurityRegressionIT n/n, ApprovalLineEditorIT n/n, 추가 확인 @Order 번호
- 확인한 것 / 확인 안 한 것:
- 후속 작업·결정 필요:
```

---

## S00 — 기반 (2026-12-08 기준)
- 3중 보안, ERP 직원·부서 동기화(`11`), 조직도(`16`), 결재 7종(일반 기안·설비투자 품의서·휴가신청서·명함신청서·연구소 ISO·문서등록·비자발급 신청), 결재선 편집·나의 결재선(`12`), 결재 의견(`17`), 게시판 공유·첨부·#53 댓글 보안 수정.
- 알려진 공백: 후결 없음, 대결 설정 화면/API 없음, 문서 이력 조회 없음, SLA(`sla_timeout_hours`) 미사용, 휴가 양식에 총무팀 합의 없음, 결재 PDF는 텍스트 전용.
  (S01에서 결재 PDF 텍스트 전용을 뺀 나머지를 해소했다.)

## S01 — 결재 코어 확장 (2026-12-08)
- 스펙: docs/specs/S01_approval_core.md
- Step 1 계획 승인: 2026-12-08 "권장안으로 승인"
  - 휴가신청서는 양식 옵션 `allow_trailing_agreement`로 부서장 결재 → 총무팀 합의
  - PDF 워터마크는 ASCII만 (한글 글꼴은 S02)
  - 공문 수신은 같은 법인 부서만
  - 대결자는 같은 법인 재직자 누구나
- DB: `18_approval_core.sql` (재실행 가능, `deploy.sh` 7b 목록·`TEAM_OWNERSHIP.md` 원장 반영)
  - `approval_documents`: `status_changed_at`, `due_at`, `origin_doc_id`, `doc_kind`(INTERNAL/OUTBOUND)
  - `approval_line_steps`: `status_changed_at`, `due_at`, `target_dept_id`. 부서 참조 행은 `approver_user_id` 없이 `target_dept_id`만 갖는다 (CHECK).
  - `approval_line_steps` 삭제 권한: 미처리 행만 지울 수 있다 (회수용, RESTRICTIVE 정책).
  - `approval_form_templates.allow_trailing_agreement`. LEAVE_FORM은 기본 결재선이 원래 값일 때만 부서장 결재(12h) → GA_TEAM 합의(24h)로 바꾼다.
  - 새 테이블 `approval_role_depts`, `approval_receipts`: 둘 다 `company_code` FORCE RLS(tenant_only)에 최소 권한.
- 백엔드:
  - 결재선
    - 후결 `POST_APPROVAL`: 맨 끝에만, 최대 3명. 최종 승인 뒤 PENDING이 되고, 확인(APPROVE/DELEGATE)만 받으며 문서는 APPROVED를 유지한다.
    - 부서 참조 `deptReferenceIds`: 최대 5개, 같은 법인 활성 부서만.
    - 공문 `docKind=OUTBOUND`와 `receiverDeptIds`(최대 10개): 결재 완료 뒤 수신 부서에 도착한다.
    - 역할 단계(예: GA_TEAM)는 `approval_role_depts` 매핑 부서의 부서장으로 풀린다. 매핑이 없으면 422로 막는다(fail-closed).
  - 전결하면 남은 결재·합의 단계는 SKIPPED로 닫는다.
  - 단계 진입 때 `due_at = 진입 시각 + sla_timeout_hours`. 목록 응답에 `delay`(NONE/ON_TRACK/AT_RISK/OVERDUE, 경고 비율 0.8)와 `dwell_hours`를 조회할 때 계산해 넣는다.
  - API
    - `GET documents/{id}/history`
    - `POST documents/{id}/withdraw`: 1단계 미처리일 때만
    - `POST documents/{id}/redraft`: 완료·반려 문서를 새 임시 저장으로 복사(`fieldDefs`·첨부 포함)
    - `GET/POST/DELETE approvals/agencies`: 위임자는 서버가 로그인 사용자로 정하고, 기간은 최대 90일
    - `POST approvals/receipts/{id}/assign|complete`
    - `GET/PUT admin/approval-role-depts`
  - 문서함 `RECEIVED`를 추가했다. TODO에는 내 후결 대기를, REFERENCE에는 내 부서의 부서 참조를 포함한다. 건수 응답에 `received`와 `postApproval`을 추가했다.
  - 결재 PDF에 내려받은 사용자 워터마크(`USER id / 법인 / 시각 / 등급`)를 넣는다.
  - Step 1 정리와 다른 점
    - 새 응답 필드는 기존 목록에 맞춰 snake_case로 했다.
    - 이력 API는 비참여자에게 의견을 가리지 않고 403을 준다(더 엄격).
- 프론트: `npm run build` 통과 (500kB 초과 청크 경고만)
  - 결재선 창: 후결, 부서 참조·공문 수신처 탭, 양식별 결재 뒤 합의 허용
  - 결재 화면
    - 수신 문서함, 부재·대결 설정 화면
    - 목록의 기한 임박·초과 배지와 공문 배지
    - 문서 상세: 회수·재기안 버튼, 후결 확인, 공문 접수(담당자 지정)·처리 완료, 이력 탭, 문서정보의 기한·경과·원문서
  - 관리자 화면: 양식의 "결재 뒤 합의 허용" 체크박스, 결재 역할 부서 매핑 카드
- 테스트: SecurityRegressionIT 45/45 (추가 @Order 56–61), ApprovalLineEditorIT 16/16 (추가 @Order 13–16), ApprovalTimelineTest 3/3
- 확인한 것: 위 IT 전부(실제 PostgreSQL 16 + `gw_app` RLS), 다른 법인 세션에서 수신 행이 안 보임, PDF 워터마크 문구, 프론트 타입 검사와 빌드.
- 9443 배포 (2026-12-08)
  - 묶음: `~/deploy-staging/20261208-gw-s01-ec2954b` (main `ec2954b`, 해시 확인). 사용자가 sudo로 `deploy.sh`를 실행했다.
  - 04:59:54 UTC 릴리스 교체 → 7b(스크립트 11~18) → 05:00:44 UTC 백업까지 끝났다 (`set -e`라서 7b가 실패했다면 백업 단계까지 오지 않는다). 8444 health 200, 비로그인 `/bff/v1/me` 401, 8000 200.
  - DB 직접 조회는 못 했다 (도커 소켓에 sudo 필요). 새 API 응답으로 대신 확인했다.
- `/gw/` 확인 (2026-12-08, ego-browser, 관리자 세션)
  - API
    - 건수 응답에 `received`·`postApproval` 있음
    - 목록에 `delay`·`dwell_hours`·`doc_kind`·`due_at`·`origin_doc_id`·`status_changed_at` 있음
    - 이력 200, 역할 매핑 200(비어 있음), 대결 목록 200
    - LEAVE_FORM: `allow_trailing_agreement=true`, 기본 결재선 DEPT_HEAD 12h → GA_TEAM 합의 24h
  - 화면
    - 수신 문서함·부재·대결 설정 메뉴
    - 완료 문서: 재기안 버튼, 이력 탭(상신·승인), 문서정보의 문서 종류·처리 기한·현 상태 경과
    - 대결 설정 화면
    - 결재선 창: 부서 참조·공문 수신처 탭과 부서 추가 버튼, 후결·결재 뒤 합의 안내
    - 관리자: 결재 역할 부서 매핑 카드, 휴가신청서 "결재 뒤 합의 허용" 체크·총무팀 역할 표시
  - 실제 상신·결재·회수·공문 접수는 화면에서 하지 않았다 (IT가 대신 검증).
- 확인 안 한 것
  - 화면에서 상신·후결·공문 흐름 끝까지 진행
  - 후결 문서를 최종 승인 전에 후결자가 처리할 때의 응답 코드
  - 다른 법인 사용자가 이력을 조회할 때의 응답 코드
- 후속 작업·결정 필요
  - 2026-12-08 사용자 요청으로 9443 KR 법인에 GA_TEAM → 총무팀(`ERP-0101020000`) 매핑을 등록했다 (관리자 > 결재양식 관리 > 결재 역할 부서 매핑). 휴가신청서 기본 결재선이 결재 → 합의 2명으로 풀리는 것을 확인했다(200).
  - 매핑이 없을 때 화면에는 결재선이 "없음"으로만 보이고 이유(422)가 안 나온다. 기본 결재선을 못 불러올 때 안내를 띄우도록 보완이 필요하다.
  - 관리자 양식 편집에서 기본 결재선을 저장하면 단계별 `timeoutHours`가 빠진다. 기존 화면이 원래 다루지 않던 값이고, 휴가신청서를 다시 저장하면 기한이 사라지므로 보완이 필요하다.
  - 대결 권한(`approval_agencies`)이 부여된 사용자의 결재 대기함에 위임자 문서가 보이는지는 기존 TODO 규칙대로다. 대결자 화면에서 바로 찾을 수 있게 할지 정해야 한다.
  - 한글 워터마크·PDF 서식은 S02에서 한다. → S02에서 PDF 본문은 한글 표 양식이 되었다. 워터마크는 그대로 ASCII(사번·법인·UTC·보안등급)다.

## S02 — 양식 엔진: 버전 관리·종이양식 JSON 렌더러 (2026-12-08)
- 스펙: docs/specs/S02_form_engine.md, 계약: docs/contracts/field_schema.json
- Step 1 계획 승인: 2026-12-08 "S01을 머지했어요, main을 최신화하고 S02 시작해 주세요" (권장안 그대로 진행)
  - 기존 7개 양식은 schema 그대로 version 1(게시)로 옮긴다. schemaVersion 이 없으면 1로 읽고, v1 화면 결과는 바꾸지 않는다.
  - 버전 표는 양식과 같은 shared_global RLS. ALL 양식의 버전은 SYSTEM_ADMIN만 쓴다.
  - 조회 항목 원본은 허용 목록 3개만(approval_document, erp_user, erp_department). 대외비 문서는 조회 결과에서 뺀다.
  - 한글 PDF 글꼴: 나눔고딕(OFL) 내려받기 승인 "Yes, download it"
- DB: `19_approval_form_versions.sql` (재실행 가능, `deploy.sh` 7b 목록·`TEAM_OWNERSHIP.md` 원장 반영)
  - 새 표 `approval_form_versions`: FORCE RLS, shared_global(양식과 같은 방식). `gw_app`은 SELECT/INSERT/UPDATE만, DELETE 없음.
  - 가드 트리거
    - 법인 코드는 부모 양식에서 가져온다.
    - 게시·폐기된 버전의 정의는 바꿀 수 없다.
    - 상태는 DRAFT→PUBLISHED, PUBLISHED→RETIRED만 갈 수 있다.
  - `approval_form_templates.current_version_id`, `approval_documents.form_version_id` 추가.
  - 기존 양식마다 version 1(게시)을 만들어 채운다. 시드 13·15가 매 배포 다시 돌므로 끝에서 `schema_json`을 현재 버전으로 다시 맞춘다.
- 백엔드
  - 양식 버전 API `/bff/v1/admin/approval-forms/{formId}/versions`
    - 목록, 초안 만들기(정의가 없으면 현재 버전 복제), 초안 고치기, 게시, 폐기
    - 상태가 안 맞으면 409
    - 기존 양식 저장(만들기·고치기)은 정의가 바뀔 때만 새 버전을 게시한다.
  - 정의 검증 `ApprovalFormFields`
    - 새 형식: number, date, user, dept, file, app_lookup, label
    - v2 전용 `layout`(모든 항목을 한 번씩 배치, 열 폭 확인)과 `permissions`(단계·역할·항목 확인)
    - 한도: 항목 200개, placeholder·help, 숫자 min/max, 첨부 1~10개
  - 단계 권한 `ApprovalFormAccess`
    - 기본: 기안 단계는 editable, 그 밖의 단계는 readonly. 역할 규칙이 일반 규칙보다 먼저이고, 같은 수준이면 가장 좁은 권한을 쓴다.
    - hidden 항목은 그 단계 사용자 응답에서 정의와 값을 함께 뺀다 (목록·상세·PDF·메일 요약).
    - 기안할 때 고칠 수 없는 항목을 보내면 403.
    - 결재 처리 요청의 `fields`는 그 단계에서 editable인 항목만 받는다. 아니면 403.
  - 조회 API `GET /bff/v1/approvals/lookup?source=&q=`: 최대 20건, 대외비 제외. 저장할 때 서버가 id로 다시 조회해 표시 이름을 채운다(화면 값은 믿지 않음).
  - file 항목은 그 문서의 첨부 번호만 받는다. 업로드는 기존 결재 첨부(`AttachmentValidator`)를 거친다.
  - 문서 payload에 `formSchemaVersion`·`formLayout`·`formPermissions` 스냅샷을 남긴다. 목록 응답에 `editable_fields`를 추가했다(추가만).
  - PDF `ApprovalPdfLayout`
    - 한글 표 양식: 제목, 문서 정보, 결재란(최대 8칸), 제목 줄, 구역·열 배치(배치 없으면 한 줄씩), 내용·기안의견
    - 나눔고딕을 PDF에 포함한다(`resources/fonts`, OFL 사본 동봉, `*.ttf binary`).
    - 요청자 단계의 숨김 항목은 PDF에서도 빠진다. 워터마크와 보안 줄은 그대로다.
- 프론트 (`npm run build` 통과)
  - `FormRenderer`(새 컴포넌트)
    - 모드: edit / view / print
    - 배치가 없으면 기존 표 그대로(v1 화면 동일). 배치가 있으면 구역·열·span 표로 그린다.
    - 기안 단계 숨김 항목은 입력 화면에서 빼고, 필수 확인도 기안자가 입력하는 항목만 한다.
  - `FormFields`
    - 새 형식 입력·보기: 숫자, 날짜, 사원·부서·문서 조회(검색해서 고르기), 첨부 고르기, 안내 글
    - 도움말 표시, v2 표(행 수, 열 형식, 행 수 0이면 자유 입력)
  - 결재 화면
    - 서버가 준 `editable_fields`만 입력칸으로 바꾸고, 승인·합의 때 그 값만 보낸다(반려 때는 안 보냄).
    - 「인쇄」 버튼: 문서 종이만 A4로, 가로 양식은 가로로 인쇄한다.
  - 관리자
    - 양식 버전 패널: 목록, 새 초안(현재 버전 복제), 게시·폐기, 정의 보기
    - 기존 설계 화면에서 v2 양식을 저장해도 배치·권한·v2 표 정의를 그대로 보낸다.
- 테스트: SecurityRegressionIT 48/48 (추가 @Order 62–64), ApprovalLineEditorIT 17/17 (추가 @Order 17, PDF 숨김 검사 포함), 결재 단위 테스트 21/21 (새 `ApprovalFormSchemaTest` 6개)
- 9443 배포 (2026-12-08)
  - 묶음: `~/deploy-staging/20261208-gw-s02-6dc370f`. 커밋 전 작업 트리를 임시 인덱스로 묶었다(트리 `6dc370f`, HEAD 대비 25개 파일). tar 안 CRLF 0개, 서버에서 해시 확인을 마쳤다.
  - 사용자가 sudo로 `deploy.sh`를 실행했다. 05:46 UTC 릴리스 교체(SQL 19 포함). 8444 health 200, 비로그인 `/bff/v1/me`·`/approvals/lookup` 401, 8000 200.
- `/gw/` 확인 (2026-12-08, ego-browser, 관리자 세션)
  - 관리자 > 결재양식 관리 > 휴가신청서
    - 버전 패널에 v1 「게시 · 사용 중」(SYSTEM, 배포 때 채움)
    - 기존 항목 설계와 미리보기는 예전과 같다.
  - 완료된 v1 문서 `KR-2026-000006`
    - 상세 화면이 예전과 같다(항목 표, 결재란).
    - 「PDF 출력」 옆에 「인쇄」 버튼이 있다.
  - PDF를 내려받아 열었다: 한글 제목, 문서 정보, 결재란(김대원·승인), 제목·항목 표, 사번 워터마크 모두 정상.
  - 새 결재 → 휴가신청서 입력 화면이 예전과 같다. 저장·상신은 하지 않았다.
- 확인 안 한 것
  - 서버에서 v2 양식으로 기안·결재: 배치 화면, 새 항목 형식, 조회 검색, 총무팀 합의자의 단계 입력. IT로만 검증했고, 테스트 서버에 v2 버전을 게시하지 않았다.
  - 브라우저 인쇄 미리보기, 가로(A4_LANDSCAPE) 양식 PDF·인쇄
  - 대결자가 단계 입력 항목을 고치는 경우
- 후속 작업·결정 필요
  - 재기안하면 file 항목이 옛 문서의 첨부 번호를 가리킨다. 첨부를 다시 골라야 하므로 재기안 때 비우거나 옮겨 주는 처리가 필요하다.
  - 조회 항목의 `copyFields`(고른 레코드 값을 다른 항목으로 복사)는 정의 검증만 있고 화면·서버에서 채우지 않는다. S03 디자이너와 함께 정한다.
  - 역할이 붙은 기안 단계 규칙은 화면에서 계산하지 않는다(서버만 판정). 그런 양식이 생기면 서버가 판정한 값을 내려줘야 한다.
  - 관리자가 버전을 게시한 직후, 열려 있던 설계 화면에서 그대로 저장하면 옛 정의로 새 버전이 또 게시된다. 게시 뒤 설계 화면을 다시 불러오게 해야 한다.
  - 기존 설계 화면에서 v2 양식에 항목을 추가하면 배치에 없는 항목이라 서버가 400으로 거부한다. 배치 편집은 S03 디자이너에서 한다.
  - 결재란은 PDF에서 8칸까지만 보인다. 워터마크 한글화는 하지 않았다.
  - 대외비 문서는 조회 항목에서 고를 수 없다. 필요하면 정책을 정한다.

## S03 — 3단 Drag & Drop 노코드 양식 디자이너 (2026-12-08)
- 스펙: docs/specs/S03_form_designer_ui.md, 계약: docs/contracts/field_schema.json
- Step 1 계획 승인: 2026-12-08 "권장안으로 승인"
  - DnD 라이브러리 없음: HTML5 기본 API, 키보드 대안(Alt+방향키 이동, Delete 삭제, 팔레트 Enter 추가)
  - 되돌리기: 세션 안 50단계, 같은 칸 연속 입력(1초 안)은 한 단계
  - 조회 항목 `copyFields`는 화면에 열지 않음 (정의에 있으면 보존)
  - 서버 400 문구에서 라벨·key로 항목을 찾아 캔버스에 표시, 못 찾으면 위쪽 경고만
- DB·백엔드: 변경 없음. 관리자 양식 저장(`PUT /admin/approval-forms/{id}`)에 schema를 보내지 않으면 정의·버전을 그대로 두는 기존 동작을 쓴다.
- 프론트 (`npm run build` 통과, 500kB 청크 경고만)
  - `components/designer/`
    - `designerModel.ts`: 순수 함수 상태 모델 (배치·이동·span·복제, key 변경 때 배치·권한·반차·조회 복사 참조 동기화, 권한 규칙 정리, 서버 `ApprovalFormAccess`와 같은 규칙의 `stageAccess`, 저장 전 정리·검증, 되돌리기)
    - `FormDesigner.tsx`: 3단 틀, 버전 API 연동(초안 저장·게시·새 버전으로 복사·폐기), 미리보기 3종(기안자 / 결재자(단계·역할 선택) / 인쇄)
    - `Palette.tsx`, `Canvas.tsx`(A4 종이, 머리글·결재란·문서번호 자리, 구역 1~4열, 고른 항목 도구), `PropertyPanel.tsx`, `PermissionMatrix.tsx`(기안/결재/합의/참조/열람 × 기본·편집·읽기·숨김, 역할 규칙), `Toolbar.tsx`
  - 캔버스 구역 표는 S02 `FormRenderer`(edit)를 그대로 쓴다. `FormRenderer`에 선택 prop `cellProps`를 추가했고(없으면 기존 화면과 같음), `draftAccess`는 `stageAccess(…, "DRAFT")`로 바꿨다(동작 같음).
  - 관리자 화면: 옛 `FormDesigner.tsx`·`FormVersionPanel.tsx`를 지우고 새 디자이너로 교체. 양식 정보 카드(이름·처리 기한·보안 등급·카테고리·기본 결재선)는 그대로이고, 이 카드의 「저장」은 더 이상 입력 항목 정의를 바꾸지 않는다. 새 양식은 항목 없는 본문 입력 양식으로 만든 뒤 디자이너에서 새 버전으로 설계한다.
  - 대외비·전사 공통(ALL) 양식은 실제 역할 목록에 SYSTEM_ADMIN이 없으면 편집 버튼을 숨긴다(HR_ADMIN은 보기만). 서버가 다시 막는다.
- 테스트
  - SecurityRegressionIT 48/48, ApprovalLineEditorIT 17/17 (서버 변경 없음, `%USERPROFILE%\gwtest` worktree에서 실행)
  - 모델 자체 점검: `node scripts/designer-selfcheck.ts` (frontend/portal-web, 새 의존성 없음) 12개 묶음 통과
- 확인한 것: 타입 검사·빌드, 모델 자체 점검, 회귀 IT
- 확인 안 한 것
  - 브라우저 화면 전체 (9443 배포 전). 끌어 놓기·키보드 이동·미리보기·저장·게시 흐름은 실제 화면에서 아직 보지 않았다.
  - 스펙 수동 시나리오: 휴가신청서 새 버전 복사 → 2열 배치 → 총무팀 합의에만 편집 항목 → 미리보기 3종 → 게시 → 기안 화면
- 후속 작업·결정 필요
  - 9443 스테이징 (2026-12-08): `~/deploy-staging/20261208-gw-s03-eb0e213`. 커밋 전 작업 트리를 임시 인덱스로 묶었다(트리 `eb0e213`, HEAD 대비 14개 파일, SQL 변경 없음). `core.autocrlf=false`로 묶어 tar 안 CRLF 0개, 서버에서 `sha256sum -c` 통과.
  - 1차 적용 (2026-12-08 06:50 UTC, `eb0e213`): 사용자가 `deploy.sh` 실행. 8444 health 200, 비로그인 `/bff/v1/me` 401, 8000 200, 배포 JS에 디자이너 문구 확인.
  - `/gw/` 확인 1차 (ego-browser, 관리자 세션): 관리자 > 결재양식 관리 > 휴가신청서에서 3단 디자이너가 열린다. v1 「게시 · 사용 중」·읽기 전용 안내, 팔레트, A4 캔버스(결재란 기안·부서장·총무팀), v1 항목 3개가 1열 구역으로 배치됨.
  - 발견한 버그: v1 양식을 「새 버전으로 복사」하면 400 "구역 제목은(는) 1~100자여야 합니다." v1→v2 변환이 빈 구역 제목 `""`을 넣었고, 서버는 제목이 있으면 1~100자를 요구한다. `normalize`에서 빈 구역·머리글 제목을 빼도록 고치고 자체 점검(9-1)에 넣었다. 오류 문구는 화면에 그대로 나왔다(초안은 만들어지지 않음).
  - 수정본 스테이징: `~/deploy-staging/20261208-gw-s03-14cf349` (트리 `14cf349`, CRLF 0개, 서버 `sha256sum -c` 통과). 사용자가 `deploy.sh` 실행, 07:07 UTC 릴리스 교체 (health 200, 비로그인 `/me` 401, 8000 200).
  - `/gw/` 확인 2차 (ego-browser, 관리자 세션, 휴가신청서)
    - 「새 버전으로 복사」 → v2 초안 생성 (오류 없음)
    - 구역 2열·제목 「신청 내용」, 끌어 놓기로 휴가 기간을 휴가 종류 옆으로, 휴가 사유 너비 2
    - 팔레트 「여러 줄 글」을 새 줄에 끌어 놓기 → 이름 「총무팀 확인」, key `gaMemo`
    - 권한: 기안 숨김, 합의·총무팀 편집. 되돌리기·다시하기 확인
    - 임시 저장 → 서버의 v2 초안 정의가 계약 예시와 같은 모양(배치 3줄, 권한 2규칙), v1은 게시·사용 중 그대로
    - 미리보기: 기안자 보기 3항목 입력(총무팀 확인 숨김) / 결재자 보기 합의+총무팀이면 총무팀 확인만 입력, 역할 없음·결재 단계는 모두 읽기 / 인쇄 보기 3항목 읽기
    - 게시 (사용자 승인 "게시해 주세요"): 휴가신청서 v2 「게시 · 사용 중」, v1은 「게시」로 남음
    - 기안 화면(전자결재 > 새 결재 진행 > 휴가신청서, 저장·상신 안 함): 「신청 내용」 2열 구역, 휴가 종류|휴가 기간 한 줄, 휴가 사유 넓은 칸, 「총무팀 확인」은 안 보임. 기본 결재선 결재(부서장) → 합의(총무팀)
  - 화면 보완 필요
    - 오른쪽 속성 패널(300px)에서 단계별 권한 표가 넘쳐 옆으로 잘린다.
    - 기안 화면에서 숨김 항목만 있는 줄이 빈 줄로 얇게 남는다 (S02 렌더러가 숨김 칸 자리를 비워 두는 동작).
    - → 둘 다 고쳤다: 권한 표는 머리줄에 기본·편집·읽기·숨김을 두고 칸에는 라디오만(aria-label), `FormRenderer`는 줄의 모든 항목이 숨김이면 줄을 그리지 않는다. 스테이징 `~/deploy-staging/20261208-gw-s03-547076d` (CRLF 0개, 해시 확인). 사용자가 `deploy.sh` 실행, 07:20 UTC 릴리스 교체(health 200, 비로그인 `/me` 401, 8000 200).
    - `/gw/` 확인: 권한 표가 패널 폭(300px) 안에 들어간다(넘침 없음). 휴가신청서 기안 화면은 두 줄(휴가 종류|휴가 기간, 휴가 사유)만 나오고 빈 줄이 없다.
    - 남은 보완: 창이 좁으면 캔버스가 430px 정도로 줄어 휴가 종류 선택 상자가 옆 칸에 겹친다(가로 스크롤은 된다). 관리자 화면 왼쪽 양식 목록(260px)과 3단이 한 줄을 나눠 쓰기 때문이다.
    - → 고쳤다 (2026-12-09): 배치 표 칸 안의 선택·날짜 입력은 칸 폭을 넘지 않고(`max-width: 100%`, 기안 화면 공통), 디자이너 종이는 최소 폭 620px이라 더 좁으면 가로 스크롤된다. 빌드 통과. 묶음 트리 `9eecad2`(CRLF 0개). hytest 연결이 한때 끊겼다가(`No route to host`) 다시 연결된 뒤 `~/deploy-staging/20261209-gw-s03-9eecad2`에 스테이징했다(서버 `sha256sum -c` 통과). 적용 뒤 확인하니 칸 겹침은 사라졌지만, 창이 좁을 때 팔레트·속성 패널이 폭을 유지해 캔버스가 1100px 창에서 11px까지 눌렸다.
    - → 다시 고쳤다: 디자이너(`.dz`)를 컨테이너로 두고, 디자이너 폭 900px 이하면 속성 패널을 캔버스 아래로, 600px 이하면 팔레트까지 한 줄로 내린다. 종이 최소 폭은 440px로 낮췄다. 같은 CSS를 실제 화면에 넣어 재 보니 1920px 창은 3단(캔버스 454px), 1280px는 2단, 1100px는 1단이었고, 모든 폭에서 칸 넘침 0개·가로 스크롤 없음. 묶음 `~/deploy-staging/20261209b-gw-s03-c15befc` 스테이징(해시 7/7), 사용자가 적용했다. `/gw/` 확인: 배포된 CSS에 컨테이너 규칙이 있고, 디자이너 배치가 사전 확인과 같다(1920 3단·1280 2단·1100 1단, 칸 넘침 0, 가로 스크롤 없음). 휴가신청서 기안 화면도 1920·1100·900px에서 칸 넘침 0, 두 줄만 나온다(기안은 저장·상신하지 않음). 이번 확인에서 서버 상태(SSH)는 따로 보지 않았다.
  - 확인 안 한 것: 총무팀 합의자가 실제 결재 화면에서 「총무팀 확인」을 입력하는 흐름(상신이 필요해 하지 않음, IT·미리보기로만 확인), 키보드 이동(Alt+방향키)의 실제 화면 동작, 가로 용지
  - 표 열의 select 형식 선택지 편집은 없다 (기존 select 열은 보존만).
  - 캔버스 머리글의 결재란은 기본 결재선 칸 수로 그린 자리 표시일 뿐이다. 실제 결재란·문서번호는 문서 화면·PDF가 그린다.
- 병합 (2026-12-09): 커밋 `ad717eb`, PR arcond/HY_GW#60을 사용자가 main에 병합했다(병합 커밋 `d3a3516`). 9443에 배포된 내용과 같아 재배포는 필요 없다. 원격 브랜치 `feat/form-s03-designer`와 테스트용 worktree `%USERPROFILE%\gwtest`는 남겨 두었다.
