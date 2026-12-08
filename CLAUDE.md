# CLAUDE.md — Global Groupware Platform

One chat = one feature session (S01–S25). Read `docs/PROGRESS.md`, the session spec in `docs/specs/`, and `docs/contracts/` before any work. `README.md` "개발 규칙 (보안)" and `docs/TEAM_OWNERSHIP.md` remain binding.

## Tech Stack
- Backend: Java 21, Spring Boot 3.4 (Gradle 8.11, no wrapper), `JdbcTemplate` first (JPA only for outbox/`TenantRlsHelper`), OIDC (Keycloak 26) BFF session, OpenPDF, jsoup (`RichTextSanitizer`).
- Frontend: React 19 + TypeScript 5.7 + Vite 6, no router (tab state in `main.tsx`), no UI lib (`src/styles/portal.css`), TipTap v3. Served under `/gw/` via `GW_BASE_PATH`.
- Infra: PostgreSQL 16, Redis, Mailpit, docker compose (`infra/`), hytest 9443 deploy (`deploy/hytest/`).
- Tests: JUnit 5 + Testcontainers (`postgres:16-alpine`) loading every `infra/db/*` script; app connects as `gw_app`.

## Folder Structure
```
libs/common-authz/            AuthContext, @RequireGroupwareAuthz + GroupwareAuthzAspect, EmbeddedHybridPolicyEvaluator, TenantRlsHelper, IpCidrMatcher
services/local-e2e-runtime/   The only backend app. Package com.groupware.runtime.{approval,board,mail,audit,portal,common,security,config}
frontend/portal-web/src/      api/bffClient.ts, context/GroupwareContext.tsx, pages/*, components/{FormDesigner,FormFields,ApprovalLineDialog,OrgChartDialog,...}
infra/db/NN_*.sql             Ordered, idempotent init scripts (01–17). Reserve the next number in docs/TEAM_OWNERSHIP.md ledger
deploy/hytest/                9443 deploy, nginx, /gw/ gate, deploy.sh (7b list of SQL files is hard-coded)
archive/layered-services/     Reference only. Never build, never copy code from it
docs/                         PROGRESS.md, contracts/, specs/, HANDOFF_20261203.md
```
A new domain = a new package under `com.groupware.runtime` that reuses `common`.

## 3-Layer Security Architecture
1. **Network (nginx/CIDR)**: 8443 `/gw/` is gated by `auth_request /_gw_access` (admin-only) in `deploy/hytest/front/hy-portal-front.conf`. Internal network = `GROUPWARE_INTERNAL_NETWORKS`; proxy headers trusted only from `GROUPWARE_TRUSTED_PROXIES`.
2. **Dual authorization**:
   - Pre-check: every API takes `AuthContext ctx` and `@RequireGroupwareAuthz(resource, action)` (tenant isolation + admin RBAC only; denials audited by `CentralAuditDenialRecorder`).
   - Resource check: `ResourceAuthorizer.require(...)` with attributes **read from the DB** (security level, approvers, viewers, target company). NEVER use request-body values as authz attributes.
   - Session security: `BffSecurityConfig` (OIDC PKCE, CSRF cookie `XSRF-TOKEN`, `/bff/**` → 401).
3. **PostgreSQL FORCE RLS**: app role `gw_app` is NOSUPERUSER NOBYPASSRLS. Policies use `gw_current_company()` (fail-closed when unset). Every DB method calls `rlsAudit.applyRls(ctx)` **first** inside `@Transactional` (`set_config(..., true)` is transaction-local).

## Agent Delegation & Escalation Rule (STRICT)
- The main agent MUST own: Step 1 design/architecture, all security/RLS/authz/approval-line core logic, final integration, build/test verification, and `docs/PROGRESS.md` updates.
- Delegate to subagents ONLY simple, repetitive, or independent work: codebase scanning, boilerplate DTO/record/types, simple UI markup, unit test drafts, doc drafts. Every delegation states explicit file boundaries (files it may touch, files it must not).
- Subagents MUST NOT touch `infra/db/*` RLS/grants, `libs/common-authz`, `ResourceAuthorizer`, `ApprovalLineResolver`, approval decision logic, or the two regression ITs.
- Escalation: if a subagent hits the same error 2+ times, or meets a design change or a security/transaction conflict, the main agent IMMEDIATELY takes over and resolves it. Never re-delegate a failed task unchanged.

## Non-Negotiable Invariants
- Every new business table MUST have `company_code` and `FORCE ROW LEVEL SECURITY` with `company_code = gw_current_company()` (or the existing shared-global variant), plus minimal `gw_app` GRANTs, in the same idempotent script. History/audit tables: SELECT/INSERT only.
- New `infra/db` scripts: reserve the number in `docs/TEAM_OWNERSHIP.md` and add the file to the `deploy/hytest/deploy.sh` 7b list.
- ERP tables (`erp_users`, `erp_departments`, `user_dept_assignments`) are READ-ONLY. NEVER add INSERT/UPDATE/DELETE to them in app code. Only `gw_sync_erp_directory()` (owner account) writes them.
- File uploads MUST reuse `AttachmentValidator` (extension whitelist, magic bytes, filename/path-traversal block, 20MB) and `AttachmentStorage` (`company/UUID.ext`, root escape rejected); signature images use `SignatureImageValidator`. No new ad-hoc validators.
- Documents keep a snapshot of form field definitions (`fieldDefs` in `payload_json`); old documents MUST still render after any form change.
- BFF response fields are additive only; removing/renaming requires fixing the consuming screen in the same PR.
- CONFIDENTIAL content stays masked in lists, mails, PDFs, and comments per existing rules.
- Both `SecurityRegressionIT` and `ApprovalLineEditorIT` MUST pass before completing any session. New checks append after the current max `@Order`.
  `gradle :services:local-e2e-runtime:test --tests "com.groupware.runtime.SecurityRegressionIT" --tests "com.groupware.runtime.ApprovalLineEditorIT"` (Docker required)
- Keep the `/gw/` admin-only gate and Mailpit during development. Full staff cutover is deferred to S25.
- No secrets, passwords, API keys, employee CSV, or ERP prices in code, docs, logs, or chat.
- Production groupware (gw.hynux.net) and production ERP: read-only. The 8000 portal is never touched.

## Out of Scope (decline and record in PROGRESS.md if asked)
Automated NTS / 4-major-insurance tax filing, year-end tax calculation engine, custom mail server / spam filter, banking CMS auto-transfer, physical access card (TAG) hardware integration.

## Mandatory Session Workflow
1. **Step 1 — Plan Approval (no code)**: read spec + contracts, list tables/APIs/screens/tests and RLS impact, get explicit user approval.
2. **Step 2 — Backend + Tests**: SQL script, backend, IT checks; both regression ITs green.
3. **Step 3 — Frontend + Build**: UI, `npm run build` (`tsc --noEmit && vite build`) green; record the manual `/gw/` check result.
4. **Step 4 — Update `docs/PROGRESS.md`**: session row, verified / not verified, follow-ups.
Do not skip or merge steps. Do not start a step before the previous step's gate passes.

## Language Rule
- Always explain plans, summaries, and replies to the user in Korean.
- Keep all UI labels, user-facing messages, and Korean approval domain terms in Korean (기안, 결재, 합의, 후결, 전결, 대결, 참조/열람, 겸직, 총무팀 합의, 재기안, 공문).
- New/changed code carries Korean comments explaining behavior and security intent (existing rule).
