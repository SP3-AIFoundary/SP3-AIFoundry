# EPIC-04 completion report: knowledge-base management

Status: **built and verified by your runs (`mvn clean verify`, `npm test`, `npm run build` all green, reported later).** Section 2 records what I had seen when this was written.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| FR-KB-001 create, update and archive knowledge bases | Done in API and UI. Archive is reversible (restore); nothing is deleted | V14-V16, `knowledge` package, Customer Studio screens |
| FR-KB-002 a tenant keeps several knowledge bases | Done. No limit per tenant (C-08) | same |
| Tenant isolation | Done twice over: tenant from the token only, plus row-level security | `CallerContext`, V16 |
| Customer-facing UI | New app `sp3-customer-studio-ui` with sign-in, shell and Knowledge Bases screens (C-02) | `sp3-customer-studio-ui/` |
| Document counts, per-base settings, sharing | Not in scope by decision (C-09, C-10, C-12); documents arrive with EPIC-05 | |

## 2. Evidence
- **Database:** the three migrations (V14-V16) passed 53 SQL checks on PostgreSQL 16 in my sandbox. Your `mvn clean verify` of that patch ran 111 integration tests with 2 failures; both were wrong expectations in my tests (a 201-character name hits the column type before the check constraint, and an old EPIC-02 test said members have no permissions). I sent a fix patch.
- **Not seen by me:** the results of `mvn clean verify` after the test-fix and backend patches, and `npm install`, `npm test` and `npm run build` for the new app. **Nothing below the database layer is confirmed by a run I have seen.**
- Tests written: `KnowledgeSchemaMigrationIT` (6), `KnowledgeRulesTest` (6 unit tests), `KnowledgeApiIT` (10: permission matrix for all roles, name rules, versions, archive and restore, filters, tenant isolation, role loss, inactive tenant, audit); front end about 110 Vitest cases across the new app (about 50 new for knowledge bases, the rest adapted from the admin portal).
- The name and description cleaning logic of the backend was run on its own and passed. Nothing else in the backend or UI was compiled here.
- Not tested anywhere: the two apps together against a running service in a browser, accessibility with a screen reader, load or concurrency, and an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V14__knowledge_bases.sql`, `V15__knowledge_permissions.sql`, `V16__knowledge_grants_and_row_level_security.sql` |
| Backend | `sp3-platform-service/.../platform/knowledge/` (8 classes) |
| Customer Studio | `sp3-customer-studio-ui/` |
| API spec | `EPIC-04-api-spec.md` |
| Other docs | `EPIC-04-analysis-and-plan.md`, `EPIC-04-decisions-and-database.md`, `EPIC-04-backend-knowledge-bases.md`, `EPIC-04-customer-studio-ui.md` |
| Patches (in order) | phase1 analysis, phase2 database, phase2 test fixes, phase3 backend, phase4 customer studio, phase5 docs |

### File list
- Database: 3 migrations; `KnowledgeSchemaMigrationIT` (new); `IdentitySchemaMigrationIT` (permission counts).
- Backend (new): `KnowledgePermissions`, `KnowledgeDtos`, `KnowledgeText`, `KnowledgeIfMatch`, `KnowledgeBaseRepository`, `KnowledgeBaseService`, `KnowledgeBaseController`; tests `KnowledgeRulesTest`, `KnowledgeApiIT`.
- Backend (changed): `UserManagementApiIT` (members and reviewers now hold `TENANT_KB_READ`).
- Customer Studio: the whole new folder (about 64 files, including copied-and-adapted auth and shell code from the admin portal).
- Nothing in EPIC-01 to EPIC-03 production code was changed.

## 4. Known limitations
1. Sign-in for a user in several tenants shows "not supported yet" (open decision C-13).
2. Invitation links point at the admin portal unless you set `SP3_IDENTITY_INVITATION_BASE_URL` (open decision C-14).
3. No "unsaved changes" warning in the edit form.
4. The Customer Studio shares no code with the admin portal; auth and shell fixes must be repeated in both.
5. The sign-in layer already refuses tokens of inactive tenants, so the service-level checks for suspended and closed tenants are a second line of defence; the integration test only checks that nothing changed.
6. `KnowledgeIfMatch` duplicates the model registry's helper to avoid touching EPIC-03.
7. List search is a simple "name contains"; no full-text search and no sort options (always by name).
8. Provider-independent but outstanding from EPIC-03: Secret Manager resolver, streaming and embeddings, live tests of OpenAI, Anthropic and Gemini.

## 5. Decisions
C-01 to C-12 approved by you ("as recommended"). New and open: **C-13** (tenant choice at sign-in; needs an EPIC-02 change to list tenants) and **C-14** (invitation link per user type; EPIC-02 change). Neither blocks this epic.

## 6. Setup
- Backend: no new settings. Flyway applies V14-V16 on start.
- Customer Studio: `cd sp3-customer-studio-ui && npm install && npm start` (http://localhost:4201, proxies `/api` to port 8080). To send tenant invitations there: start the service with `SP3_IDENTITY_INVITATION_BASE_URL=http://localhost:4201/accept-invitation`.
- To try it: create a tenant in the admin portal, invite its owner (the invitation link is written to the local invitations folder), accept it in the studio, sign in, open Knowledge bases.

## 7. Still outstanding from earlier
- Rotate the database password that was in git history.
- Independent security review of the authentication code before production.
- Leftover disabled `PRVD_NVIDIA` provider entries (harmless).
- EPIC-03 completion report still says the NVIDIA adapter was not tested live; it was (2026-12-17, ok in 1660 ms).
