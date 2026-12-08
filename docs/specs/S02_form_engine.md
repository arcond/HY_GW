# S02 — 양식 엔진: 버전 관리 · 종이양식 JSON 렌더러 (WYSIWYG 노코드 1/3)

참고: `docs/contracts/field_schema.json` (schemaVersion 2), `ApprovalFormFields.java`, `components/FormFields.tsx`.

## 목표
양식 정의를 버전으로 관리하고, 같은 JSON 하나로 기안 입력 화면·문서 보기·인쇄/PDF가 종이 양식과 같은 모양으로 나오게 한다. S03 디자이너와 S04 변환기가 이 엔진 위에서 동작한다.

## 현재 상태
- `approval_form_templates.schema_json` 한 칸을 덮어쓴다. 버전 테이블 없음.
- 문서는 `payload_json.fieldDefs`에 저장 시점 정의를 스냅샷하므로 옛 문서는 열린다.
- 필드 형식: text, textarea, select, dateRange, richtext, grid, cascade. 서버 검증은 `ApprovalFormFields`.
- 렌더링은 `FormFields.tsx` 1열 나열. PDF는 텍스트 전용.

## 범위

### 1. DB (새 스크립트, 번호 예약)
- `approval_form_versions`: `company_code`, `version_id`, `form_id`, `version_no`, `schema_json JSONB`, `status`(DRAFT / PUBLISHED / RETIRED), `created_by`, `created_at_utc`, `published_at_utc`. UNIQUE(form_id, version_no). FORCE RLS(양식과 같은 shared_global — `ALL` 양식 버전은 SYSTEM_ADMIN만 쓰기).
- `approval_form_templates.current_version_id` 추가. 기존 `schema_json`은 마이그레이션에서 version 1로 복사하고, 호환을 위해 게시 때 같은 값으로 계속 갱신한다.
- `approval_documents.form_version_id` 추가 (새 문서부터). `fieldDefs` 스냅샷은 계속 저장한다 (불변식).
- 게시된 버전은 수정 불가 (UPDATE는 status 전이만, 트리거로 막는다).

### 2. 백엔드
- `FormSchemaValidator`: `field_schema.json` 규칙을 서버 코드로 검증 (key 중복, layout이 없는 필드 참조, permissions 참조, app_lookup `source` 허용 목록, file 필드 제한). JSON Schema 라이브러리를 새로 넣지 않고 `ApprovalFormFields`를 확장한다.
- 단계별 필드 권한 강제: 결재 처리 요청에서 해당 단계가 `editable`인 필드만 값 변경을 받는다. `hidden` 필드는 그 단계 사용자 응답에서 제거한다 (화면 숨김만으로 끝내지 않음).
- 새 필드 형식 검증: number(min/max), date, user/dept(ERP 읽기 조회로 존재·같은 법인 확인), file(`AttachmentValidator` 재사용, 결재 첨부와 같은 저장소), app_lookup(서버 허용 쿼리 + `ResourceAuthorizer`), label(값 없음).
- API
  - `GET /admin/approval-forms/{id}/versions`, `POST .../versions`(DRAFT 생성), `PUT .../versions/{vid}`(DRAFT만), `POST .../versions/{vid}/publish`, `POST .../versions/{vid}/retire`.
  - `GET /approvals/lookup?source=&q=` (app_lookup 조회, 최대 20건).
- PDF: 문서의 `fieldDefs` + `layout`으로 표 형태 PDF (결재란 박스, 문서번호, 섹션/열 배치). S01 워터마크 유지.

### 3. 프론트엔드
- `FormRenderer` (새 컴포넌트): schemaVersion 1·2를 모두 그린다. 모드: `edit`(기안) / `view`(상세) / `print`(인쇄 CSS, A4). 단계 권한에 따라 필드 잠금.
- 기존 `FormFields.tsx` 호출부는 `FormRenderer`로 교체하되 v1 화면 결과가 같아야 한다.
- 관리자 양식 화면에 버전 목록·게시·폐기 버튼 (디자이너 UI는 S03).

### 4. 테스트
- 단위: `FormSchemaValidator` (잘못된 key·layout 참조·permissions·app_lookup source 거부).
- ApprovalLineEditorIT: 버전 게시 뒤 새 문서는 새 버전, 옛 문서는 옛 `fieldDefs`로 열림 / 단계 권한 `editable` 외 필드 변경 거부 / `hidden` 필드 응답 제거.
- SecurityRegressionIT: 다른 법인 버전 조회·게시 거부, ALL 양식 버전 쓰기는 SYSTEM_ADMIN만, app_lookup이 볼 수 없는 문서를 돌려주지 않음, file 필드 형식 검증.

## Step 1에서 결정할 것
1. 게시 시 진행 중(IN_PROGRESS) 문서는 옛 버전 유지 (기본) — 확인.
2. 인쇄는 브라우저 인쇄 CSS만 할지, PDF와 같은 레이아웃까지 맞출지.
