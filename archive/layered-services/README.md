# 보관: 계층 분리 서비스 뼈대 (layer1~3)

**빌드·배포·테스트 대상이 아니다.** 기준 백엔드는 `services/local-e2e-runtime` 이다 (2026-12 결정).

## 보관 이유
- RLS 세션 변수(`applyRls`)를 한 곳도 적용하지 않는다. `gw_app` 으로 접속하면 행이 보이지 않고, 슈퍼유저로 접속하면 법인 격리가 사라진다.
- PR #1·#2 의 보안 수정(결재선 서버 계산, 게시판 역할, 비밀댓글·대외비 마스킹, 메일함 수신자 필터, 사전 검사 거부 기록)이 반영되지 않았다.
- BFF 토큰 교환(`BffTokenExchangeService`)은 교환 실패 시 원래 사용자 토큰을 그대로 하위 서비스로 넘긴다 (범위 축소 의도와 반대).
- `layer3-hr-erp-sync` 는 메인 클래스가 없어 실행 파일을 만들 수 없다.

## 참고 용도
runtime 에 아직 없는 기능의 설계를 옮길 때만 참고한다. **코드를 그대로 복사하지 말고** runtime 규칙(README의 개발 규칙: `applyRls(ctx)`, `@RequireGroupwareAuthz`, DB 값으로 재판정, 감사 기록)에 맞춰 다시 구현한다.

| 기능 | 위치 |
| --- | --- |
| 게시판 첨부파일 업로드·다운로드 (확장자 화이트리스트, 경로 조작 방어) | `layer3-board-service/.../BoardFileController`, `BoardFileValidatorService` |
| 전자서명 이미지 검증 (형식·512KB 제한) | `layer3-approval-service/.../SignatureController` |
| 결재 PDF 워터마크 서비스 | `layer3-approval-service/.../ApprovalPdfExportService` |
| 메일 공급자 추상화 (Mailpit / Microsoft 365 Graph) | `layer3-mail-service/.../adapter` |
| 게이트웨이 경계 필터, RFC 8693 토큰 교환 | `layer1-api-gateway`, `layer2-portal-bff` |
| ERP 동기화 | `layer3-hr-erp-sync/.../ErpSyncService` |
