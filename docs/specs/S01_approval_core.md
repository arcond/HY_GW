# S01 — 결재 코어 확장

참고: `docs/contracts/state_machines.md` 1·2절, `docs/contracts/work_links_spec.md` 3절, README "개발 규칙 (보안)".

## 목표
운영 그룹웨어 대비 남은 결재 격차를 메운다: 결재 수신함, 공문, 부서 참조, 문서 이력, 재기안, 대결 설정, 후결/전결 정리, 휴가 양식 총무팀 합의, 결재 PDF 워터마크, `due_at`/`status_changed_at`.

## 현재 상태 (S00)
- 전결(ARBITRARY) ✅. 대결은 `approval_agencies` + `hasValidAgency` 백엔드만 있음 (설정 API·화면 없음).
- 후결 없음. 전결 뒤 남은 단계가 PENDING으로 남음.
- `approval_histories`는 기록만 하고 조회 API가 없다.
- PDF는 OpenPDF 텍스트 전용, `downloadDecision`이 관여자로 제한.
- 휴가신청서(LEAVE_FORM) 결재선에 합의 단계 없음.
- `sla_timeout_hours`는 있으나 쓰이지 않음.

## 범위

### 1. DB (새 스크립트 1개, 번호는 DB 번호 대장에 예약 — 예: `18_approval_core.sql`)
- `approval_documents`: `status_changed_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `due_at TIMESTAMPTZ NULL`, `origin_doc_id BIGINT NULL`(재기안 원문서), `doc_kind VARCHAR(20) DEFAULT 'INTERNAL'`(INTERNAL / OUTBOUND 공문).
- `approval_line_steps`: `status_changed_at`, `due_at`, `target_dept_id VARCHAR NULL`(부서 참조). `step_type`에 `POST_APPROVAL`, `DEPT_REFERENCE` 추가, `decision_status`에 `WAITING`, `POST_APPROVED`, `SKIPPED` 추가 (CHECK 제약이 있으면 교체).
- `approval_receipts` (공문 수신): `company_code`, `doc_id`, `receiver_dept_id`, `status`(RECEIVED / ASSIGNED / DONE), `assignee_user_id`, `received_at_utc`. 같은 법인 부서 수신만 (다른 법인 수신은 Step 1 결정 사항).
- 모든 새 테이블: `company_code` + FORCE RLS(tenant_only) + 최소 GRANT. 이력은 SELECT/INSERT만.
- 휴가신청서 `default_steps_json`에 **총무팀 합의** 추가. `GA_TEAM`(총무팀) 역할은 ERP 부서 코드 매핑 또는 `erp_role_overrides`로 정의한다 (ERP 테이블 쓰기 금지).
  - 주의: 현재 규칙상 "마지막 단계는 APPROVAL"이다 → **Step 1에서 결정**: A) 양식 옵션 `allowTrailingAgreement`로 완화(운영과 같은 부서장 결재 → 총무팀 합의), B) 부서장 결재 → 총무팀 합의 → 총무팀장 결재.
- `deploy/hytest/deploy.sh` 7b 목록에 추가.

### 2. 백엔드 (`com.groupware.runtime.approval`)
| 기능 | API | 핵심 규칙 |
|---|---|---|
| 문서 이력 | `GET /approvals/documents/{id}/history` | `approval_histories` + 열람 기록. 문서 열람과 같은 판정(관여자·대외비 가림) |
| 재기안 | `POST /approvals/documents/{id}/redraft` | 기안자만, REJECTED/APPROVED 문서. 새 DRAFT에 내용·첨부 복사(새 키, `AttachmentStorage`), `fieldDefs` 스냅샷 유지, `origin_doc_id` 연결 |
| 회수 | `POST /approvals/documents/{id}/withdraw` | 첫 단계가 PENDING일 때만 → DRAFT |
| 대결 설정 | `GET/POST/DELETE /approvals/agencies` | 본인 것만. 대결자는 같은 법인 재직자, 기간 최대 90일, `agency_scope` ≤ 본인 보안등급. 감사 로그 |
| 후결 | 결재선 단계 `POST_APPROVAL` | 문서 APPROVED 시 WAITING → PENDING, 확인 시 POST_APPROVED. 문서 결과 불변. 후결 단계는 전결·반려 불가 |
| 전결 정리 | 기존 ARBITRARY | 뒤 APPROVAL 단계를 SKIPPED로 변경 (이력 남김) |
| 부서 참조 | 결재선 `DEPT_REFERENCE` + `target_dept_id` | 부서원은 `REFERENCE` 문서함에서 본다. 판정은 DB의 활성 부서 배정으로 |
| 공문 | `doc_kind=OUTBOUND` + 수신 부서 지정 → 최종 승인 시 `approval_receipts` 생성 | 수신 부서 접수·담당자 지정. 대외비 공문은 기존 가림 규칙 |
| 결재 수신함 | `GET /approvals/documents?box=RECEIVED` | 기존 box에 추가만 (응답 필드 삭제 금지), `/inbox/counts`에 `received` 추가 |
| PDF 워터마크 | 기존 `/pdf` | 각 페이지에 다운로드한 사람 이름·사번·UTC 시각·법인을 반투명 대각선으로. 대외비는 "대외비" 표시. 문구는 서버 값만 |
| due/체류 | 목록·상세 응답에 `statusChangedAt`, `dueAt`, `dwellHours`, `delay` 추가 | `work_links_spec.md` 3절 판정 |

- 모든 전이: `SELECT ... FOR UPDATE` → 전이표 확인 → `status_changed_at`·`due_at` 갱신 → 이력 INSERT, 한 트랜잭션.
- 알림 제목: `[후결 요청]`, `[공문 수신]`, `[대결 지정]`. 대외비는 제목 미포함. 개발 중 메일은 Mailpit.

### 3. 프론트엔드 (`pages/ApprovalPage.tsx`, 새 컴포넌트는 `components/`)
- 문서함 메뉴: 결재 수신함(공문) 추가.
- 문서 상세: 변경이력·열람기록 탭, 재기안·회수 버튼, 지연 배지(정상/임박/지연).
- 결재선 편집 창: 후결, 부서 참조(조직도에서 부서 선택) 유형 추가.
- 결재 설정: 부재/대결 설정 화면.

### 4. 테스트 (`@Order`는 기존 최대 번호 뒤)
- SecurityRegressionIT: 이력 조회는 관여자만·대외비 가림, 재기안·회수는 기안자만, 대결 설정은 본인만·다른 법인 대결자 거부, 공문 수신 RLS 격리, 부서 참조는 해당 부서원만, PDF 워터마크에 요청자 정보 포함.
- ApprovalLineEditorIT: 후결 단계 순서·문서 결과 불변, 전결 뒤 SKIPPED, 휴가 양식 총무팀 합의 결재선, 부서 참조 저장, `due_at` 계산.

## 범위 밖
외부 기관 전자 문서유통, 결재 문서 메일 발송, 인쇄 레이아웃(S02 렌더러에서 처리).

## Step 1에서 결정할 것
1. 휴가 양식 총무팀 합의 위치 (A / B).
2. 다른 법인 부서로 공문 수신 허용 여부 (기본: 같은 법인만).
3. 대결자 범위: 같은 부서만 / 같은 법인 전체.
