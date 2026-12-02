# 참고 8개 GitHub 저장소 실소스 분석 및 아키텍처 반영 매핑

> 2026-12 기준: 아래에 나오는 JPA 엔티티·layer 서비스 클래스는 `archive/layered-services` 로 옮겨져 빌드되지 않는다.
> 실제 동작 코드는 `services/local-e2e-runtime` 의 도메인 패키지(approval, board, mail, audit)에 있다.

실제 클론하여 분석한 8개 오픈소스 저장소의 핵심 도메인 모델과 아키텍처 패턴을 4계층 글로벌 그룹웨어 뼈대에 아래와 같이 통합했습니다.

| 참고 저장소 | 분석된 원본 핵심 클래스/패턴 | 본 프로젝트 반영 위치 및 개선 내용 |
| :--- | :--- | :--- |
| **JoinWorkGW** | `AgencyVO`(대결/위임), `ApprovalLineVO`(결재/합의/참조), `AdminApprovalController` | `ApprovalAgencyEntity`, `ApprovalLineStepEntity`, `AdminApprovalFormController` (법인 격리 `company_code` 및 UTC 기간 검증 추가) |
| **SunghoPaint_Groupware** | `ApprovalUpTypeVO`/`ApprovalTypeVO`(상·하위 계층형 결재 양식함), `SignatureController` | `ApprovalFormCategoryEntity` + `ApprovalFormTemplateEntity` (관리자가 카테고리·양식 JSON 스키마를 동적 추가) |
| **antwork** | `BoardCategoryController`, `BoardCommentController`(비밀댓글), `EmailAspect`(AOP 메일 알림) | `BoardMasterEntity`, `BoardCommentEntity`(비밀댓글), `ApprovalMailNotificationConsumer`(Outbox 기반 비동기 메일 알림) |
| **todakTodak** | `NoCheckVO`(공지 읽음 확인), `EworkFormController`, `AbstractMailSender` | `BoardReadReceiptEntity`(공지 읽음 추적), `MailProviderAdapter`(Mailpit/M365 추상화) |
| **approval-work-flow-** | `WorkflowRule`(`Standard`/`Fast-Track`/`Critical`), `WorkflowStep`(`role`, `timeout` SLA) | `ApprovalFormTemplateEntity`의 `workflowType` 및 `defaultStepsJson`(직책 기반 결재선 + SLA 타임아웃) |
| **workflow-approval-system** | `Workflow`, `ApprovalStep`, `ApprovalHistory`(`fromStatus`→`toStatus` 감사 이력) | `ApprovalDocumentEntity`, `ApprovalHistoryEntity`(JPA 엔티티 + UTC 타임스탬프 전이 이력) |
| **click2approve** | `IAccessScopeProvider`, `IAccessPolicy`, `IAuditContext`, `IEventOutboxRepository` | `AuthContextArgumentResolver`(요청별 검증 컨텍스트 자동 주입), `PolicyEvaluator`(하이브리드→OPA 교체점), `EventOutboxEntity`(트랜잭셔널 아웃박스) |
| **neozhu/workflow** | 다단계 결재 워크플로우 설정(Workflow Configuration) 및 My Tasks 분리 개념 | 관리자 결재선/양식 동적 구성 API 및 프론트엔드 기안/결재함/관리자 탭 구조 |

## v3 추가 이식 내역 (전자서명 · 결재 PDF 출력 · 게시판 첨부파일)
- **SunghoPaint_Groupware (`SignatureController`)** → `archive/layered-services/layer3-approval-service/.../SignatureController.java`, `UserSignatureEntity`, `user_signatures` 테이블 (PNG/JPEG 512KB 검증 + SHA-256 해시 + RLS)
- **SunghoPaint_Groupware (`PDFController`)** → `archive/layered-services/layer3-approval-service/.../ApprovalPdfController.java`, `ApprovalPdfExportService` (OpenPDF + 출력자/보안등급/UTC 워터마크 + ABAC `DOWNLOAD` 통제 + `no-store`)
- **antwork (`BoardFileController`, `BoardFileValidatorService`)** → `archive/layered-services/layer3-board-service/.../BoardFileController.java`, `BoardFileValidatorService`, `board_attachments` 테이블 (확장자 화이트리스트 + Path Traversal 방어 + 보안등급별 Edge 캐싱/차단 분기)
