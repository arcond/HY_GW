# Global Enterprise Groupware Platform (v2 — 실소스 패턴 통합 뼈대)

8개 참고 GitHub 저장소의 실제 소스 구조를 분석해 **전자결재·게시판(관리자 동적 추가 포함)·이메일 어댑터(Mailpit 개발 / Microsoft 365 상용 표준)**를 통합하고, **4계층 보안 아키텍처 + 하이브리드 내장형 권한 모듈(`common-authz`) + PostgreSQL RLS + ERP SSOT 동기화**를 적용한 멀티모듈 Git 프로젝트입니다.

## 주요 개선 사항 (v2)
1. **8개 저장소 실소스 도메인 통합**: `docs/SOURCE_MAPPING.md` 참조 (대결/위임 `ApprovalAgencyEntity`, 계층형 결재양식, SLA 워크플로우 규칙, `ApprovalHistory` 상태전이 이력, 공지 읽음확인 `BoardReadReceiptEntity`, 트랜잭셔널 아웃박스 `EventOutboxEntity`).
2. **`AuthContext` 자동 바인딩 (`click2approve` `IAccessScopeProvider` 패턴)**: `AuthContextArgumentResolver`가 Gateway/BFF 헤더에서 인증·법인·겸직·사내망 속성을 자동 주입합니다.
3. **실제 JPA 엔티티 + PostgreSQL RLS 세션 격리**: `TenantRlsAspect`가 DB 트랜잭션 시작 시 `SET LOCAL app.current_company_code`를 실행해 4계층 데이터 격리를 강제합니다.
4. **프론트엔드 TypeScript 빌드 검증 완료**: `frontend/portal-web`은 Vite + TypeScript로 실제 컴파일·번들링 검증을 통과했습니다.

## 원격 Git 푸시 및 로컬 실행
```bash
# 1. 내 원격 Git에 푸시
cd global-groupware-platform
git remote add origin <본인의_Git_저장소_URL>
git push -u origin main

# 2. 로컬 인프라(Keycloak, PostgreSQL 16 + RLS 스키마, Redis, Mailpit) 기동
docker compose -f infra/docker-compose.yml up -d

# 3. 프론트엔드 로컬 실행
cd frontend/portal-web && npm install && npm run dev
```
