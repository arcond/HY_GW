# S04 — 양식 관리 리뉴얼 · 구 양식 HTML→JSON 변환기 (WYSIWYG 노코드 3/3)

참고: `docs/contracts/field_schema.json`, S02 버전 API, S03 디자이너.

## 목표
1. 양식 관리 화면을 카테고리·법인·상태·버전 중심으로 다시 만든다.
2. 구 양식을 schemaVersion 2 JSON으로 옮긴다.
   - (가) 이 저장소의 옛 형식 `{"fields":["title","content"]}` 및 v1 양식 → v2 자동 변환.
   - (나) 운영 그룹웨어(gw.hynux.net)의 HTML 양식(약 70종) → v2 초안 변환. 운영 시스템은 **조회만** 하며, HTML 원본은 관리자가 내려받아 업로드한다.

## 범위

### 1. 양식 관리 리뉴얼 (프론트 + 기존 API)
- 목록: 카테고리 트리, 법인(KR/CN/VN/ID/ALL) 필터, 상태(사용/중지), 현재 게시 버전·DRAFT 여부, 마지막 수정자·일시, 사용 문서 수.
- 동작: 새 양식, 복제(다른 법인으로 복제는 대상 법인 관리자만), 사용 중지, 버전 이력, 디자이너 열기(S03), 기본 결재선.
- 기존 API에 필드 추가만 한다. 필요한 조회는 `GET /admin/approval-forms?category=&company=&status=`.

### 2. 변환기 (백엔드, `approval.migration` 패키지)
- `POST /admin/approval-forms/import` (multipart, HTML 파일 1~20개) → 각 파일을 **DRAFT 버전**으로 만든다. 바로 게시하지 않는다.
- 업로드 보안: `AttachmentValidator` 재사용. 허용 확장자에 `html`이 없으므로 **변환 전용 검증 경로**를 같은 클래스에 추가한다 (확장자 `.html/.htm`, 1MB 이하, UTF-8/EUC-KR 디코드, NUL 거부, 파일명 검증 동일). 파일은 저장하지 않고 메모리에서 변환 후 버린다.
- 파싱: jsoup으로 읽기만 한다. `<script>`, `<style>`, 이벤트 속성, 외부 리소스는 무시. 결과 JSON 안의 라벨·안내문은 일반 텍스트로만 넣는다 (HTML 그대로 저장 금지).
- 매핑 규칙 (초안):
  | HTML | v2 필드 |
  |---|---|
  | `<input type=text>` | text |
  | `<input type=number>` | number |
  | `<input type=date>` / 날짜 2개 연속 + "~" | date / dateRange |
  | `<textarea>` | textarea |
  | `<select>` + `<option>` | select (options) |
  | 반복 행 `<table>` (헤더 + 입력 셀) | grid (columns) |
  | 라벨 셀 `<th>`/`<td>` + 입력 셀 | 같은 행 → layout 행, 라벨 = 인접 셀 텍스트 |
  | 결재란 표 | 무시 (결재선은 `default_steps_json`) |
  | 인식 불가 요소 | label 필드 + 변환 보고서에 경고 |
- 응답: 양식별 변환 보고서 `{fileName, formId, versionId, fieldCount, warnings[]}`.
- v1 → v2 자동 변환: `fields` 그대로, `layout` = 1열 섹션, `schemaVersion: 2`. 마이그레이션 스크립트가 아닌 관리자 버튼(양식별·일괄)으로 실행하고 DRAFT 버전으로 만든다. 옛 문서 `fieldDefs`는 건드리지 않는다.

### 3. 테스트
- 단위: 변환기 매핑 (샘플 HTML 픽스처 — 실제 운영 양식이 아닌 직접 만든 샘플), script/이벤트 속성 제거, 인식 불가 경고.
- SecurityRegressionIT: import는 관리자만·법인 범위, `.html` 외 확장자·대용량·바이너리 거부, 변환 결과에 HTML 태그 미포함, ALL 양식 import는 SYSTEM_ADMIN만.
- ApprovalLineEditorIT: 변환 → 디자이너 수정 → 게시 → 기안·결재 흐름.

## 범위 밖
운영 그룹웨어 자동 크롤링·로그인 스크립트, 운영 문서(데이터) 이관.

## Step 1에서 결정할 것
1. 운영 HTML 양식 확보 방법과 1차 이관 대상 목록 (우선순위 10종).
2. EUC-KR 지원 필요 여부.
