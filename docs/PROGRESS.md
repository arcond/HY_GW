# 개발 진행 기록 (1채팅 = 1기능)

세션마다 요약표에 한 행을 추가하고, 아래에 세션 절을 하나 만든다. 배포 상세 기록은 `docs/HANDOFF_20261203.md`에 둔다.

## 요약표

| 세션 | 기능 | 상태 | PR / 커밋 | 회귀 IT (Security / LineEditor) | 비고 |
|---|---|---|---|---|---|
| S00 | 기반: 3중 보안(nginx·CIDR / `@RequireGroupwareAuthz`+`ResourceAuthorizer` / FORCE RLS `gw_app`), ERP 조직도 동기화, 결재 7종·결재선 편집·전결·대결(백엔드), 게시판(#53 댓글 보안 수정) | 완료 | ~#55 (`6729856`) | 39 / 12 | 9443 배포, `/gw/` 관리자 전용 |
| S01 | 결재 코어 확장 (`specs/S01_approval_core.md`) | 완료 | #57 (`ec2954b`) | 45 / 16 | 9443 배포·`/gw/` 확인 2026-12-08. KR GA_TEAM → 총무팀 매핑 완료 |
| S02 | 양식 엔진: 버전 관리·종이양식 JSON 렌더러 | 대기 | | | |
| S03 | 3단 Drag & Drop 노코드 디자이너 UI | 대기 | | | |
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
  - 한글 워터마크·PDF 서식은 S02에서 한다.
