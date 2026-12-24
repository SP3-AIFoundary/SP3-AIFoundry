# EPIC-08 completion report: assistants

Status: **database, backend and Customer Studio verified by your runs (`mvn clean verify`, `npm test` and `npm run build` reported "All green" after phases 2, 3 and 4). Chat, real providers and retrieval quality have NOT been verified, and chat does not exist yet (EPIC-09).** Read section 2. I did not record test counts for phases 3 and 4; the last count I saw was 183 tests after phase 2, before the phase 3 and 4 tests were added.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| Create, edit, list, archive and restore assistants (H-11, H-12) | Done | `assistant/`, `features/assistants` |
| Draft and immutable versions, publish, copy an old version back (H-02) | Done | V24, `AssistantService` |
| Chat model per version, temperature, output limit (H-06) | Done | V24, configuration panel |
| 1 to 10 knowledge bases with one shared embedding model (H-07) | Done: checked at publish and again for "needs attention" | `AssistantReadiness` |
| Retrieval limit, minimum match, "nothing found" message (H-08) | Done (saved per version; used by the playground; chat will use them) | V24, playground |
| Instructions plain text, required to publish, never logged (H-09) | Done | `AssistantRules`, audit contents tested |
| Playground is a retrieval preview (H-10) | Done | `AssistantPlaygroundService`, Studio "Try a question" |
| Access by role and department, effective at once, audited (H-03, H-04, H-05) | Done | `AssistantAccessService`, Access tab |
| Available assistants for ordinary users (H-13) | Backend done (`GET /available`); no Studio screen until EPIC-09 | `AssistantController` |
| Stale edits and conflicts (H-14) | Done | `ASSISTANT_VERSION_CONFLICT`, If-Match |
| Tenant isolation, no browser-supplied tenant | Tenant from the token only; composite keys; row-level security; tested with a second tenant | V24, V25, `AssistantApiIT.tenantIsolation` |
| Chat answers, citations, streaming | Not built: EPIC-09 | |

## 2. Evidence
- **Database (V24, V25):** 143 SQL checks passed on PostgreSQL 16 in my sandbox; on your machine `AssistantSchemaMigrationIT` ran green. Two earlier test files needed new permission counts (`phase2-fix-1`), and a test-only Hikari pool cap fixed 28 connection-exhaustion errors in `TenantApiIT` (`phase2-fix-2`).
- **Backend (phase 3 and its endpoint addition in phase 4):** `mvn clean verify` green on your machine. Tests: `AssistantRulesTest`, `AssistantReadinessTest`, `AssistantApiIT` (create, draft editing, publish and versions, archive and restore, access policy per role and department, needs-attention, second-tenant isolation, playground with a fake provider, audit contents).
- **Customer Studio (phase 4):** `npm test` and `npm run build` green. Specs: text rules, API client, list, create, editor, configuration panel, access panel.
- **Not tested anywhere:**
  - Any real chat model call (none is made yet) and any real embedding call from the playground; the minimum match setting is uncalibrated.
  - Studio against a running service in a browser; screen-reader use.
  - Load and speed; an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V24__assistants.sql`, `V25__assistant_permissions_grants_and_row_level_security.sql` |
| Backend | `assistant/` (new); small additive edits to `ApiException`, `DepartmentRepository`, `DepartmentService`, `DepartmentController` |
| Customer Studio | `features/assistants/*` (new), `app.routes.ts`, `app.html`, `styles.css` |
| Tests | `AssistantSchemaMigrationIT`, `AssistantRulesTest`, `AssistantReadinessTest`, `AssistantApiIT`, Studio specs; test config `src/test/resources/config/application.properties` |
| API spec | `EPIC-08-api-spec.md` |
| Other docs | `EPIC-08-analysis-and-plan.md`, `EPIC-08-decisions-and-database.md`, `EPIC-08-backend-assistants.md`, `EPIC-08-assistant-studio-ui.md` |
| Patches (in order) | `phase1` analysis, `phase2-database`, `phase2-fix-1`, `phase2-fix-2`, `phase3-backend`, `phase4-studio`, `phase5-docs` |

## 4. Known limitations
1. No chat yet; "ready" means the configuration is complete, not that an answer was ever generated.
2. "Needs attention" is computed for the page being listed, not as a filter across all assistants.
3. The playground uses the saved settings and the caller's own document access, so an owner sees only what they are allowed to read.
4. Each playground question is sent to the embedding provider (F-12). No quotas or cost records until EPIC-10.
5. Instructions are plain text; no templates, variables or per-user instructions.
6. A user who may use an assistant but cannot read some documents gets answers only from the documents they can read (by design; EPIC-09 must keep it).
7. Passage text is untrusted document content; EPIC-09 must treat it as data, never as instructions.
8. Access lists name roles and departments, not individual people.
9. No screen lists available assistants for ordinary users yet.

## 5. Decisions
H-01..H-14 were taken with my recommended defaults ("approve defaults", 2026-12-23). Additions you have not been asked about before: the read-only endpoint `GET /assistants/access-options` (the existing roles endpoint has no role ids), and the department delete rule (a department named in an assistant's access list cannot be deleted).
- **F-12 is yours to confirm** (embedding text and now questions leave the platform).
- Still open: **C-13** (tenant choice at sign-in), **C-14** (invitation link per user type), and 5 to 10 real example questions to calibrate the minimum match.

## 6. Setup
- No new software. Flyway applies V24 and V25 on start.
- Setting (optional): `sp3.assistants.max-per-tenant` (default 50).
- To try it: sign in as an owner, open **Assistants**, create one, write instructions, choose a chat model (a platform administrator must have enabled one for your organisation) and knowledge bases that have an embedding model, save, publish, then set Access and use **Try a question**.
- Tests: `mvn clean verify` (needs `SP3_TEST_PG_*`), `npm test`, `npm run build`.

## 7. Still outstanding
- **Rotate the database password that is in git history.**
- Independent security review of the authentication code before production.
- Live check of NVIDIA embeddings and of the Admin Test button for embedding models (touches EPIC-03; needs your approval).
- EPIC-03: Secret Manager resolver; live tests of OpenAI, Anthropic and Gemini; its report still says NVIDIA chat was not tested live (it was, 2026-12-17); leftover disabled `PRVD_NVIDIA` entries.
- Confirm `EPIC06-studio-embedding-panel-messages.patch` and `EPIC07-phase5-docs.patch` were applied.
- Real PDF and DOCX sample files.
