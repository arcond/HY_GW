# work_links 규격 — 프로젝트 트리 연결과 SLA·체류시간 지연 판정

결재 문서·Works 항목·티켓·게시글을 프로젝트 트리에 묶고, 같은 규칙으로 지연을 판정한다. 모든 테이블은 `company_code` + FORCE RLS를 지킨다 (`CLAUDE.md` 불변식).

## 1. 테이블

### 1-1. `work_projects` (프로젝트 트리)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| project_id | BIGSERIAL PK | |
| company_code | VARCHAR(10) NOT NULL | 법인. RLS 기준 |
| parent_project_id | BIGINT NULL FK → work_projects | 트리. 같은 `company_code`만 부모가 될 수 있다 (트리거로 검사) |
| name | VARCHAR(200) NOT NULL | |
| owner_user_id | VARCHAR NOT NULL | ERP 사번 (ERP 테이블은 읽기만) |
| dept_id | VARCHAR NULL | 담당 부서 (ERP 부서 ID 참조, 쓰기 없음) |
| status | VARCHAR(20) | `ACTIVE` / `CLOSED` / `ARCHIVED` |
| created_at_utc, updated_at_utc | TIMESTAMPTZ | |

- 깊이 최대 5단계. 순환 금지 (저장 전 재귀 CTE로 검사).

### 1-2. `work_links` (연결)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| link_id | BIGSERIAL PK | |
| company_code | VARCHAR(10) NOT NULL | |
| project_id | BIGINT NOT NULL FK → work_projects | |
| target_type | VARCHAR(30) NOT NULL | `APPROVAL_DOCUMENT` / `WORKS_ITEM` / `TICKET` / `BOARD_POST` |
| target_id | BIGINT NOT NULL | 대상 PK |
| linked_by | VARCHAR NOT NULL | |
| linked_at_utc | TIMESTAMPTZ NOT NULL DEFAULT now() | |
| unlinked_at_utc | TIMESTAMPTZ NULL | 소프트 해제 |
| UNIQUE (company_code, project_id, target_type, target_id) | | |

- 연결 생성 시 서버는 대상 행을 **DB에서 다시 읽어** `ResourceAuthorizer`로 READ 권한을 확인한다. 볼 수 없는 문서는 연결할 수 없다.
- 프로젝트 화면의 연결 목록도 대상별 접근 판정을 다시 한다. 권한 없는 항목은 `masked: true`와 유형만 보여 준다 (제목 숨김).
- 연결 해제는 행 삭제 대신 `unlinked_at_utc` 소프트 해제 (이력 보존).

### 1-3. `work_sla_policies` (선택: 양식·유형별 기한 기본값)
| 컬럼 | 설명 |
|---|---|
| company_code, policy_id | |
| target_type, form_code(NULL 가능) | 적용 대상 |
| due_hours | 상태 진입 후 처리 기한 (달력 시간) |
| warn_ratio | 경고 비율 (기본 0.8) |

## 2. RLS·권한 (같은 SQL 스크립트 안에서)
```sql
ALTER TABLE work_links ENABLE ROW LEVEL SECURITY;
ALTER TABLE work_links FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS work_links_tenant ON work_links;
CREATE POLICY work_links_tenant ON work_links
  USING (company_code = gw_current_company())
  WITH CHECK (company_code = gw_current_company());
GRANT SELECT, INSERT, UPDATE ON work_links TO gw_app;  -- DELETE 없음
```
- `work_projects`, `work_sla_policies`도 같은 tenant_only 정책.
- 스크립트는 다시 실행해도 안전해야 한다 (`IF NOT EXISTS`, `DROP POLICY IF EXISTS`).
- 번호는 `docs/TEAM_OWNERSHIP.md` DB 번호 대장에 예약하고 `deploy/hytest/deploy.sh` 7b 목록에 추가한다.
- `SecurityRegressionIT`에 "다른 법인 행 조회·쓰기 거부" 확인을 추가한다.

## 3. 지연 판정 규격

판정 대상 테이블(결재 문서, 결재 단계, 티켓 등)은 아래 두 컬럼을 가진다 (S01에서 결재에 먼저 추가).

| 컬럼 | 의미 |
|---|---|
| `status_changed_at` TIMESTAMPTZ NOT NULL | 현재 상태에 들어온 시각. 상태가 바뀔 때마다 서버가 같은 트랜잭션에서 갱신 |
| `due_at` TIMESTAMPTZ NULL | 처리 기한. NULL이면 기한 없음 |

`due_at` 계산: 상태 진입 시 `status_changed_at + due_hours` (우선순위: 결재 단계 `sla_timeout_hours` → `work_sla_policies` → 없음). 기안자가 요청 본문으로 기한을 앞당길 수는 있지만 늦출 수는 없다.

판정 (서버 계산, `now()` 기준, UTC):

| 판정 | 조건 |
|---|---|
| `NONE` | `due_at IS NULL` 이거나 종결 상태(APPROVED, REJECTED, DISCARDED, CLOSED, CANCELLED) |
| `ON_TRACK` | `now() < status_changed_at + (due_at - status_changed_at) * warn_ratio` |
| `AT_RISK` | 위가 아니고 `now() < due_at` |
| `OVERDUE` | `now() >= due_at` |

- 체류시간 `dwellHours` = `now() - status_changed_at` (시간, 소수 1자리). 응답에 함께 준다.
- 판정은 조회 시 계산하고 저장하지 않는다 (배치 없이 일관성 유지).
- 프로젝트 지연 = 연결된 항목 중 가장 나쁜 판정 (`OVERDUE` > `AT_RISK` > `ON_TRACK` > `NONE`). 가린 항목도 판정은 집계에 포함하되 제목은 보이지 않는다.
- 알림(선택): `AT_RISK`·`OVERDUE` 진입 시 담당자에게 메일. 대외비는 제목 미포함 (기존 알림 규칙). 개발 중 메일은 Mailpit.

## 4. API 형태 (BFF, 응답 필드는 추가만)
```
GET  /bff/v1/works/projects?parentId=           트리 조회
POST /bff/v1/works/projects                      생성 (@RequireGroupwareAuthz resource=WORK_PROJECT action=CREATE)
POST /bff/v1/works/projects/{id}/links           {targetType, targetId}
GET  /bff/v1/works/projects/{id}/links           [{linkId,targetType,targetId,title|null,masked,status,dueAt,dwellHours,delay}]
```
