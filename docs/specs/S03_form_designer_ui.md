# S03 — 3단 Drag & Drop 노코드 양식 디자이너 UI (WYSIWYG 노코드 2/3)

참고: `docs/contracts/field_schema.json`, S02 `FormRenderer`·버전 API, 기존 `components/FormDesigner.tsx`, `pages/AdminPage.tsx`(section="forms").

## 목표
관리자가 코드 없이 종이 양식과 같은 모양의 결재 양식을 끌어다 놓아 만들고, 버전으로 저장·미리보기·게시한다. 결과물은 `field_schema.json` schemaVersion 2 JSON 하나뿐이다.

## 전제
- S02 완료 (버전 API, `FormRenderer`, 서버 `FormSchemaValidator`). 이 세션은 **프론트 중심**이며 서버 규칙을 새로 만들지 않는다. 저장 시 서버 검증 실패(400)는 필드별 오류로 보여 준다.
- 새 의존성 최소화: Drag & Drop은 HTML5 DnD 기본 API로 먼저 구현한다. 접근성(키보드 이동) 때문에 라이브러리가 필요하면 Step 1에서 승인받는다.

## 화면 구성 (3단)
| 영역 | 내용 |
|---|---|
| 왼쪽: 필드 팔레트 | 필드 형식 목록(텍스트, 여러 줄, 숫자, 날짜, 기간, 선택, 표, 계층 선택, 사용자, 부서, 첨부, 앱 연결, 안내문, 서식 있는 글). 섹션 추가 |
| 가운데: 캔버스 (WYSIWYG) | A4 종이 모양. 헤더(제목·결재란·문서번호), 섹션별 1~4열 격자. 끌어다 놓기·순서 이동·열 너비(span) 조절·삭제·복제. `FormRenderer` `edit` 모드로 실제 모양 그대로 |
| 오른쪽: 속성 패널 | 선택한 필드: 라벨, key(자동 생성·수정 가능, 규칙 `^[a-zA-Z][a-zA-Z0-9_]{0,49}$`), 필수, 도움말, 형식별 옵션(선택지·표 열·기간 사용일수·app_lookup source/표시 필드). **단계별 권한 탭**: 기안/결재/합의/참조/열람 × 편집·읽기·숨김 |

상단 도구 막대: 버전 선택, 미리보기(기안자 보기 / 결재자 보기 / 인쇄), 되돌리기·다시하기, 임시 저장(DRAFT 버전), 게시, 기본 결재선(기존 편집 창 재사용).

## 규칙
- 모든 상태는 하나의 schema JSON(state)에서 파생한다. 캔버스·속성 패널은 같은 JSON을 고친다.
- 게시된 버전은 읽기 전용. 고치려면 "새 버전으로 복사".
- key 변경은 DRAFT 버전에서만, 기존 게시 버전과 같은 key의 형식을 바꾸면 경고 (옛 문서 `fieldDefs`는 영향 없음).
- 저장 전 클라이언트 검증은 편의용일 뿐, 최종 판정은 서버.
- 대외비 양식(`min_security_level`)·ALL 양식은 SYSTEM_ADMIN만 편집 (서버가 막고, 화면은 버튼을 숨김).
- UI 문구는 모두 한국어.

## 산출물
- `components/designer/` (Palette, Canvas, PropertyPanel, PermissionMatrix, Toolbar) — 단순 마크업은 서브에이전트 위임 가능, 상태 모델·저장 연동은 메인 에이전트.
- 기존 `FormDesigner.tsx`는 새 디자이너로 교체하고 관리자 화면 진입점을 바꾼다.

## 테스트·검증
- `npm run build` 통과.
- 서버 회귀: SecurityRegressionIT / ApprovalLineEditorIT 통과 (서버 변경이 없어도 실행).
- 수동: 8443 `/gw/`에서 기존 휴가신청서를 새 버전으로 복사 → 섹션 2열 배치 → 총무팀 합의 단계에만 편집 가능한 필드 추가 → 미리보기 3종 → 게시 → 기안 화면에서 확인. 결과를 PROGRESS.md에 기록.

## Step 1에서 결정할 것
1. DnD 라이브러리 사용 여부 (기본: 사용 안 함).
2. 되돌리기 이력 범위 (기본: 세션 내 50단계).
