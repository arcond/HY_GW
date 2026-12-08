# 상태 전이표 — 결재·근태·예산·티켓

규칙
- 전이는 서버만 한다. 요청은 "동작"(action)을 보내고, 서버가 현재 상태(DB에서 `SELECT ... FOR UPDATE`)와 이 표로 다음 상태를 정한다. 표에 없는 전이는 409.
- 모든 전이는 같은 트랜잭션에서 `status_changed_at` 갱신, `due_at` 재계산(`work_links_spec.md` 3절), 이력 INSERT(append-only)를 한다.
- 행위자 판정은 DB 값으로 `ResourceAuthorizer`를 거친다.
- ✅ = 현행 구현, 🆕 = 예정 (세션 표시).

## 1. 결재 문서 (`approval_documents.status`)

| 현재 | 동작 | 다음 | 행위자 / 조건 | 이력 action_type |
|---|---|---|---|---|
| (없음) | 임시 저장 | DRAFT ✅ | 기안자 | — |
| DRAFT | 상신 | IN_PROGRESS ✅ | 기안자. 결재선 검증 통과, 문서번호 부여 | SUBMIT |
| DRAFT | 삭제 | DISCARDED ✅ | 기안자 (소프트 삭제) | — |
| IN_PROGRESS | 마지막 결재 승인 | APPROVED ✅ | 현재 단계 결재자 또는 유효 대결자 | APPROVE / DELEGATE |
| IN_PROGRESS | 전결 | APPROVED ✅ | 지정 결재자. CRITICAL 양식·합의 단계·남은 합의가 있으면 불가 | ARBITRARY |
| IN_PROGRESS | 반려 / 합의 반대 | REJECTED ✅ | 현재 단계 결재·합의자. 사유 필수 | REJECT |
| IN_PROGRESS | 회수 | DRAFT 🆕S01 | 기안자. 첫 단계가 아직 PENDING일 때만 | WITHDRAW |
| APPROVED | 후결 완료 | APPROVED 🆕S01 | 후결자 (문서 상태 유지, 단계만 바뀜) | POST_APPROVE |
| REJECTED / APPROVED | 재기안 | (새 문서) DRAFT 🆕S01 | 기안자. 새 문서에 `origin_doc_id`, 원문서는 그대로 | REDRAFT (원문서 이력) |

## 2. 결재 단계 (`approval_line_steps.decision_status`)

| step_type | 현재 | 동작 | 다음 | 비고 |
|---|---|---|---|---|
| APPROVAL | PENDING | 승인 | APPROVED ✅ | |
| APPROVAL | PENDING | 대결 승인 | DELEGATED ✅ | `acted_by_user_id` = 대결자, `approval_agencies` 유효 기간·범위 확인 |
| APPROVAL | PENDING | 전결 | ARBITRARY_APPROVED ✅ | 뒤 단계 처리: SKIPPED 🆕S01 (현재는 PENDING 행이 남음) |
| APPROVAL | PENDING | 반려 | REJECTED ✅ | |
| AGREEMENT | PENDING | 합의 / 반대 | AGREED / DISAGREED ✅ | 병렬 합의는 같은 step_order가 모두 AGREED여야 다음 단계 |
| POST_APPROVAL 🆕S01 | WAITING | 문서 APPROVED | PENDING | 후결: 최종 승인 뒤 열림, 문서 결과를 바꾸지 않음 |
| POST_APPROVAL 🆕S01 | PENDING | 확인 | POST_APPROVED | |
| REFERENCE / VIEWER | UNREAD | 열람 | READ ✅ | VIEWER는 APPROVED 뒤에만 |
| DEPT_REFERENCE 🆕S01 | UNREAD | 부서원 열람 | READ | 부서 단위, 첫 열람자 기록 |

## 3. 근태 (휴가·초과근무 신청) 🆕

| 현재 | 동작 | 다음 | 조건 |
|---|---|---|---|
| (없음) | 신청 (결재 상신 연동) | REQUESTED | 휴가 양식 결재 문서와 1:1 (`approval_doc_id`) |
| REQUESTED | 결재 APPROVED | CONFIRMED | 결재 이벤트로만 전이 (직접 API 없음) |
| REQUESTED | 결재 REJECTED / 회수 | CANCELLED | |
| CONFIRMED | 취소 결재 APPROVED | CANCELLED | 사용일 이전만. 사용일이 지나면 409 |
| CONFIRMED | 사용일 경과 | USED | 조회 시 계산 (저장 안 함) |

- 휴가 양식 결재선: 부서장 결재 → **총무팀 합의** (S01).
- 연차 잔여의 급여 연동, 연말정산 엔진, 4대보험 신고는 범위 밖.

## 4. 예산 🆕

| 현재 | 동작 | 다음 | 조건 |
|---|---|---|---|
| (없음) | 편성 | PLANNED | 부서 예산 담당 |
| PLANNED | 확정 결재 APPROVED | ACTIVE | |
| ACTIVE | 집행 품의 상신 | ACTIVE (가용액 예약 `reserved`) | 가용액 = 확정 − 집행 − 예약 ≥ 품의액, 아니면 422 |
| ACTIVE | 집행 품의 APPROVED | ACTIVE (예약 → 집행 `spent`) | |
| ACTIVE | 집행 품의 REJECTED / 회수 | ACTIVE (예약 해제) | |
| ACTIVE | 마감 | CLOSED | 회계 기간 종료. 이후 집행 불가 |

- 금액은 `NUMERIC(18,2)`. 예약·집행은 같은 트랜잭션에서 행 잠금 후 갱신한다.
- 은행 CMS 자동 이체는 범위 밖.

## 5. 티켓 (업무 요청·헬프데스크) 🆕

| 현재 | 동작 | 다음 | 행위자 |
|---|---|---|---|
| (없음) | 등록 | OPEN | 요청자 |
| OPEN | 배정 | ASSIGNED | 담당 부서 관리자 |
| ASSIGNED | 착수 | IN_PROGRESS | 담당자 |
| IN_PROGRESS | 보류 | ON_HOLD | 담당자 (사유 필수, 체류시간은 계속 흐름) |
| ON_HOLD | 재개 | IN_PROGRESS | 담당자 |
| IN_PROGRESS | 해결 | RESOLVED | 담당자 |
| RESOLVED | 확인 | CLOSED | 요청자 (또는 7일 경과 시 조회 시점 판정) |
| RESOLVED | 재요청 | IN_PROGRESS | 요청자 |
| OPEN / ASSIGNED | 취소 | CANCELLED | 요청자 |

- 지연 판정은 `work_links_spec.md` 3절. 종결 상태: CLOSED, CANCELLED.
