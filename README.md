# Global Enterprise Groupware Platform

전자결재·게시판·관리자 콘솔을 핵심 도메인으로 하는 다법인(KR/CN/VN/ID) 그룹웨어 뼈대입니다.
Keycloak OIDC(BFF 세션), 하이브리드 권한 모듈(`libs/common-authz`, RBAC + ABAC), PostgreSQL FORCE RLS,
ERP SSOT 조직 정보(겸직·부서 계층)를 기반으로 합니다. 참고 저장소 매핑은 `docs/SOURCE_MAPPING.md`를 봅니다.

## 구성

| 모듈 | 역할 |
| --- | --- |
| `libs/common-authz` | `AuthContext` 바인딩, `@RequireGroupwareAuthz` AOP, 정책 엔진, 사내망/프록시 판정 |
| `services/local-e2e-runtime` | **기준 백엔드**(`/bff/v1`, OIDC 로그인·CSRF·RLS·감사로그). `infra/Dockerfile.backend`로 빌드 |
| `archive/layered-services` | 과거 계층 분리 뼈대(layer1~3). 빌드하지 않는 참고용 보관본 — 이유는 해당 폴더 README |
| `frontend/portal-web` | React + Vite 포털 (`/bff`, `/oauth2` 를 백엔드로 프록시) |
| `infra` | docker compose (PostgreSQL 16, Keycloak 26, Redis, Mailpit, backend), DB 초기화 SQL, realm |

### 백엔드 패키지 (`com.groupware.runtime`)

| 패키지 | 내용 |
| --- | --- |
| `portal` | `/me`, `/health` |
| `approval` | 결재 양식·문서·결재 처리·PDF(`ApprovalController`), 전자서명(`SignatureController`), 결재선 계산(`ApprovalLineResolver`) |
| `board` | 게시판·게시글·비밀댓글·읽음확인(`BoardController`), 첨부파일(`BoardAttachmentController`), 가시성 판정(`BoardAccess`) |
| `mail` | Mailpit 발송·받은편지함 |
| `audit` | 관리자 감사 로그 조회 |
| `common` | RLS·감사 기록(`DbAuditAndRlsSupport`), 사전 검사 거부 기록, 리소스 재판정(`ResourceAuthorizer`), 보안등급 규칙, 알림 메일 |
| `security`, `config` | OIDC BFF 보안 설정, 로컬 CORS |

새 도메인은 패키지를 하나 추가하고 `common` 의 공통 구성요소를 쓴다. 나중에 서비스를 분리해야 하면 패키지 단위로 떼어낸다.

## 로컬 실행

```bash
# 1) 비밀값 파일 생성 — 각 값을 임의의 긴 문자열로 바꾼다. infra/.env 는 git에 올리지 않는다.
cp infra/.env.example infra/.env

# 2) 인프라 + 백엔드 기동 (최초 기동 시 infra/db/*.sql, *.sh 가 순서대로 실행된다)
docker compose -f infra/docker-compose.yml up -d --build

# 3) 프론트엔드 — 로그인은 반드시 http://localhost:5173 에서 시작한다
cd frontend/portal-web && npm install && npm run dev
```

- 시드 사용자: `admin.kr`(SYSTEM_ADMIN, KR/VN/CN/ID 부서장 겸직), `ceo.kr`(KR 법인장), `staff.kr`, `staff.vn`. 비밀번호는 `GW_DEMO_USER_PASSWORD`.
- **DB 초기화 SQL·realm 을 바꾼 경우** 볼륨을 지우고 다시 만들어야 반영된다: `docker compose -f infra/docker-compose.yml down -v` 후 2)를 다시 실행. (모든 로컬 데이터가 삭제된다)
- 같은 compose 프로젝트 이름(`infra`)을 쓰는 다른 폴더의 스택이 떠 있으면 컨테이너 이름이 충돌하니 먼저 내린다.

## 테스트

```bash
gradle test   # Docker 필요 (Testcontainers)
```

- `libs/common-authz`: 정책 엔진(법인 격리·ALL 쓰기·관리자·결재자·대외비), 클라이언트 IP/사내망 판정, IdP 역할 법인 범위 단위 테스트.
- `services/local-e2e-runtime` `SecurityRegressionIT`: PostgreSQL 16 컨테이너에 `infra/db` 초기화 스크립트를 그대로 적용하고 앱은 `gw_app`으로 접속해
  신원 헤더 위조, CSRF, 결재 순서·전결·타법인, 결재선 계산, 합의(결재 후 합의·반대 반려·전결 차단)·참조, 결재 문서함(관여 문서만·대외비 가림), 비밀댓글, 게시판 역할, 첨부파일(업로드 권한·형식 검증·등급 재판정·대외비 파일명 마스킹), 전자서명 검증, 결재 알림 수신자, 관리자 범위, RLS(세션 변수 없음·타법인 쓰기·감사로그 삭제)를 검증한다.
- GitHub Actions(`.github/workflows/ci.yml`)가 PR·main 푸시마다 위 테스트와 프론트엔드 빌드를 실행한다.

## 개발 규칙 (보안)

### 1. 법인 격리 & RLS
- 새 테이블에는 `company_code`(KR, CN, VN, ID, 전사 공통 `ALL`)를 넣는다.
- 새 테이블은 `infra/db/07_app_grants_and_rls.sql` 의 배열에 **반드시 등록**한다. 등록하지 않으면 RLS가 걸리지 않는다.
  - `tenant_only`: 활성 법인 행만 조회·쓰기 (결재 문서, 댓글, 감사로그 등)
  - `shared_global`: 활성 법인 + `ALL` 행 조회, `ALL` 쓰기는 SYSTEM_ADMIN 트랜잭션만
  - 같은 파일에서 `gw_app` 권한도 최소로 부여한다 (이력·감사 테이블은 SELECT/INSERT만).
  - 게시판은 예외: `infra/db/08_board_sharing_and_list.sql` 이 `board_masters/posts/attachments/comments` 정책을 덮어써 `board_shared_companies`에 등록된 공유 법인도 조회하게 한다 (쓰기는 자기 법인 행만). 게시판 정책을 바꿀 때는 08을 수정한다.
  - 전자결재 임시 저장·긴급·문서번호·열람자: `infra/db/09_approval_draft_viewer.sql` (`doc_no`는 상신 때 `approval_doc_no_seq`로 부여, 임시 저장 삭제는 `DISCARDED` 소프트 삭제, 열람자(`VIEWER`)는 최종 승인 뒤에만 문서를 본다).
  - 전자결재 첨부: `infra/db/10_approval_attachments.sql` (임시 저장 문서에만 기안자가 올리고 지움, 다운로드는 결재 PDF와 같은 관여자 + 보안등급 판정).
- DB 접근 메서드는 `@Transactional` 안에서 **가장 먼저** `rlsAudit.applyRls(ctx)` 를 호출한다.
  `set_config(..., true)` 는 트랜잭션 범위라 트랜잭션 밖에서 호출하면 효과가 없고, 세션 변수가 없으면 어떤 행도 보이지 않는다(fail-closed).
- 앱은 슈퍼유저가 아닌 `gw_app`(NOSUPERUSER, NOBYPASSRLS)으로만 접속한다.

### 2. 권한 & 감사
- 모든 API는 `AuthContext ctx` + `@RequireGroupwareAuthz(resource=..., action=...)` 를 붙인다. AOP는 활성 법인 격리 + 관리자 RBAC 사전 검사만 하고,
  보안등급·사내망·열람자 같은 리소스 ABAC는 판정하지 않는다 (리소스를 아직 모르므로).
- 사전 검사 거부는 `AuthzDenialRecorder` 구현체(`CentralAuditDenialRecorder`)가 `central_audit_logs` 에 사유 코드(`detail_json.reason`)와 함께 기록한다.
- 리소스 단위 판정(보안등급, 결재자, 열람자, 대상 법인)은 **DB에서 조회한 값**으로 `ResourceAuthorizer`(→ `PolicyEvaluator`)를 다시 호출한다. 요청 본문 값은 판정 속성에 넣지 않는다.
- 신원·역할·사내망은 서버가 계산한다: 사용자 = OIDC `preferred_username`, 법인·부서·직책 = ERP 배정(`user_dept_assignments`),
  사내망 = `GROUPWARE_INTERNAL_NETWORKS` CIDR, 프록시 헤더는 `GROUPWARE_TRUSTED_PROXIES` 에서 온 경우만 신뢰. `X-Active-Company` 는 겸직 법인 선택에만 쓴다.
- IdP(Keycloak) 역할은 `EMPLOYEE`, `SYSTEM_ADMIN` 만 그룹 전체에 적용된다. 법인 관리자는 ERP 배정의 `HR_ADMIN` 또는 Keycloak 역할 `HR_ADMIN_<법인>`(예: `HR_ADMIN_KR`)으로 부여한다.
- 주요 변경·다운로드는 `rlsAudit.recordAudit(...)` 로 `central_audit_logs` 에 남긴다. 거부 직후 롤백되거나 읽기 전용 트랜잭션인 경우 `recordAuditIndependently(...)` 를 쓴다.

### 3. 파일·이미지 업로드
- 게시판 첨부는 `AttachmentValidator`(확장자 화이트리스트 + 파일 시그니처 + 파일명 검증, 20MB)와 `AttachmentStorage`(키 = `법인/UUID.확장자`, 루트 밖 경로 거부)를 쓴다.
- 업로드는 게시글 작성자만, 보안등급은 요청 값이 아니라 게시글 등급을 따른다. Content-Type은 확장자로 서버가 정한다.
- 다운로드는 게시판 가시성(법인 + `read_roles`) 확인 후 DB의 보안등급으로 재판정하고, 허용·거부를 모두 감사 로그에 남긴다. 응답은 `attachment` + `no-store`.
- 저장 위치는 `GROUPWARE_BOARD_FILES_ROOT`(compose 에서는 `gw-board-files` 볼륨).
- 전자서명은 `SignatureImageValidator` 로 검증한다: `data:image/png|jpeg;base64,` 만 허용, 512KB·2000x1000 이하,
  시그니처 일치, 실제 디코드 가능, 빈 서명 거부. 저장값은 디코드한 바이트로 다시 만든 data URL이다 (화면이 `<img src>` 로 그대로 쓰기 때문).

### 4. 시간 & ERP SSOT
- DB 시간은 `TIMESTAMPTZ`(UTC), 프론트엔드는 `formatUtcToLocal` 로 표시한다.
- 사용자·조직(`erp_users`, `erp_departments`, `user_dept_assignments`)은 ERP 동기화가 원천이며 앱 계정은 읽기만 한다.
- 결재선은 양식의 `default_steps_json` 과 부서 계층(`parent_dept_id`)으로 서버가 계산한다. 결재자를 찾지 못하면 기안을 거부한다(422).
- 결재선은 결재(APPROVAL) → 합의(AGREEMENT) 순서다 (운영 그룹웨어와 같은 "결재 후 합의"). 양식의 `default_steps_json` 단계에 `"type":"AGREEMENT"` 를 줄 수 있다.
  - 기안자는 같은 법인 재직자를 합의자(최대 5명)·참조자(최대 10명)로 **추가만** 할 수 있다. 추가 합의는 양식 결재선 뒤에 붙고, 양식 결재자를 빼거나 바꿀 수 없다.
  - 합의 반대는 문서를 반려로 끝낸다. 합의 단계는 전결할 수 없고, 뒤에 합의가 남아 있으면 결재자도 전결할 수 없다.
  - 참조자는 `step_type = REFERENCE`, `step_order = 0`, 상태 `UNREAD/READ` 행으로 저장되며 결재 순서에 들어가지 않는다. 열람 권한(PDF 포함)만 있다.
- 결재 문서함(`GET /approvals/documents?box=`): `TODO`(결재 대기, 유효 대결 포함), `UPCOMING`(결재 예정), `DRAFTED`(기안), `DECIDED`(결재), `REFERENCE`(참조), `ALL`.
  같은 법인이라도 **본인이 관여한 문서만** 나오고, 대외비 문서는 관여자라도 정규직 + 사내망 조건 밖이면 제목·내용·의견을 가린다(`masked`).
- 결재 알림 수신자도 DB의 결재선·기안자로만 정한다: 상신·다음 단계 → 해당 단계 결재자(`[결재 요청]`) 또는 합의자(`[합의 요청]`), 상신 시 참조자(`[결재 참조]`), 최종 승인/반려 → 기안자. 대외비 문서는 메일 제목·본문·의견을 싣지 않는다.

### 5. 주석
- 신규·수정 코드에는 동작과 보안 의도를 설명하는 한글 주석을 단다.

## 알려진 제약 (runtime 에 아직 없는 기능)
- 게시판 첨부파일은 삭제 API와 악성코드 검사가 없다. 저장소는 로컬 디스크(볼륨)이며 객체 스토리지 연동은 아직 없다.
- ERP 동기화가 없다. 사용자·조직은 `infra/db` 시드 데이터로만 채워진다.
- 전자결재에 임시 저장, 결재 수신·공문(발송/수신), 부서 문서함, 열람(참조와 별도인 열람자) 유형이 없다.
  시드 양식(휴가 신청서 등)에는 아직 합의 단계가 정의되어 있지 않다 (운영처럼 총무팀 합의를 넣으려면 양식 `default_steps_json` 과 합의 부서 역할 정의가 필요).

위 기능의 과거 설계는 `archive/layered-services` 에 있으며, 옮길 때는 코드를 복사하지 않고 위 개발 규칙에 맞춰 다시 구현한다.
