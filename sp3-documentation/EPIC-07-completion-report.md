# EPIC-07 completion report: permission-aware retrieval

Status: **database, backend and Customer Studio verified by your runs (`mvn clean verify` 173 tests all green after `phase3-fix-1`; `npm test` all green). Retrieval quality and real embedding providers have NOT been verified.** Read section 2.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| R-01..R-04 document access rules (ACL per document, users and departments) | Done: `access_mode` TENANT or RESTRICTED, `document_acl`, departments and membership | V22, V23, `document/`, `department/` |
| Access enforced before anything leaves the database | Done: retrieval, lists and detail all use `knowledge.readable_documents` (inlined into the query plan) | V22, `ChunkSearchRepository`, `DocumentRepository` |
| Removing the last rule must not open a document | Done (refinement of G-02): explicit mode; restricted with no rows is readable by nobody | V22 |
| Changes effective at once | Done: rule evaluated per query, no cache; tested | `AccessAndRetrievalApiIT` |
| Owners and admins get no automatic access (G-03) | Done and tested | retrieval, lists |
| Hidden documents (G-04) | Done: 404 for readers; managers see all in the management list | `DocumentService` |
| Retrieval service and test endpoint (G-07) | Done: question embedded as QUERY, model checks, fail closed, audit with counts | `retrieval/`, `POST /retrieval/search` |
| Insufficient evidence (R-07, G-09) | Done: `sufficient`, optional `sp3.retrieval.min-similarity` (off, to calibrate) | `RetrievalService` |
| Studio screens | Done: departments, "who can see this", "try a question" | `features/access`, document page |
| Tenant isolation, no browser-supplied tenant | Tenant from the token only; composite tenant keys; row-level security | V22, V23 |
| Hybrid keyword search, reranking (G-10), KB-level ACL (G-11), caching (G-12) | Not built, by decision | |

## 2. Evidence
- **Database (V22, V23):** 78 new SQL checks passed on PostgreSQL 16 in my sandbox (constraints, tenant keys, the rule matrix incl. deactivated, invited, other tenant and NULL, effect of changes, plan inlining, grants, row-level security), using `real[]` in place of `vector(1024)`; the EPIC-05 (93) and EPIC-06 (90) checks still pass. On your machine `DocumentAccessSchemaMigrationIT` (7 tests) first failed once (PostgreSQL returns booleans as `t`; my test helper compared with `parseBoolean`), fixed in `phase2-fix-1`, then green.
- **Backend:** first `mvn clean verify` after phase 3: 173 tests, 1 failure in my new `AccessAndRetrievalApiIT` (an assertion looked at a list I had reset), a test-only fix in `phase3-fix-1`; then all green. Tests written: `DocumentAccessSchemaMigrationIT`, `DocumentAccessRulesTest`, `DepartmentRulesTest`, `RetrievalRulesTest`, `AccessAndRetrievalApiIT` (departments, access API, lists and detail per role, retrieval per role, error codes, audit contents); `EmbeddingIndexingIT` updated to the user-aware search.
- **Customer Studio:** `npm test` green after `phase4`. Specs: `access.api`, `access.text`, `departments.page`, `department-detail.page`, `access-panel`, `retrieval-test.page`, updated `document-detail.page`. I did not see the `npm run build` output separately.
- **Not tested anywhere:**
  - Retrieval quality: the tests use a fake provider with synthetic one-hot vectors. No real NVIDIA/OpenAI embedding call has been run, so the similarity threshold is uncalibrated.
  - Studio against a running service in a browser; screen-reader accessibility.
  - Search speed and behaviour under load; an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V22__departments_and_document_access.sql`, `V23__department_and_access_grants_and_row_level_security.sql` |
| Backend | `department/` (new), `retrieval/` (new), `document/DocumentAccess*`, changes to `DocumentRepository`, `DocumentService`, `DocumentController`, `DocumentDtos`, `ChunkSearchRepository`, `CallerContext` |
| Customer Studio | `features/access/*` (new), `documents/document-detail.page.*`, `document.models.ts`, `app.routes.ts`, `app.html`, `styles.css` |
| API spec | `EPIC-07-api-spec.md` |
| Other docs | `EPIC-07-analysis-and-plan.md`, `EPIC-07-decisions-and-database.md`, `EPIC-07-backend-retrieval.md`, `EPIC-07-customer-studio-ui.md` |
| Patches (in order) | `phase1-analysis`, `phase2-database`, `phase2-fix-1`, `phase3-backend`, `phase3-fix-1`, `phase4-customer-studio`, `phase5-docs` |

## 4. Known limitations
1. Vector search only; no keyword/hybrid search or reranking.
2. The evidence threshold is off until calibrated with real embeddings and 5-10 real example questions.
3. Each question is sent to the embedding provider (F-12). No quotas or cost records until EPIC-10.
4. Embedding status counts of a knowledge base include documents the reader may not see (counts only, no content).
5. No knowledge-base level restriction (G-11): the assistant's knowledge base list (EPIC-08) and the document list are the two gates.
6. READ is the only document permission (G-05).
7. People are picked by searching (first 10 matches); no bulk import of department members.
8. Studio's retrieval screen is for managers; ordinary users get answers through assistants (EPIC-08/09).
9. Passage text is untrusted document content; EPIC-09 must treat it as data, never as instructions.

## 5. Decisions
G-01..G-12 were taken with my recommended defaults ("approve defaults", 2026-12-21). One refinement: an explicit `access_mode` column, so that deleting the last rule cannot make a document public.
- **F-12 is yours to confirm** (embedding text and now questions leave the platform).
- Still open: **C-13** (tenant choice at sign-in), **C-14** (invitation link per user type).

## 6. Setup
- No new software. Flyway applies V22 and V23 on start (pgvector from EPIC-06 is required).
- Settings (optional, prefix `sp3.retrieval.`): `default-limit` (8), `max-limit` (20), `max-query-chars` (2000), `max-knowledge-bases` (10), `min-similarity` (off).
- To try it: sign in as an owner, create a department and add people, open a document, choose "Only the people and departments listed", and use **Try a question** as different users (members cannot open that screen; owners and admins see only what they are listed for).
- Tests: `mvn clean verify` (needs `SP3_TEST_PG_*`), `npm test`, `npm run build`.

## 7. Still outstanding
- **Rotate the database password that is in git history.**
- Live check of NVIDIA embeddings (`nvidia/nv-embedqa-e5-v5`, Embedding only, 1024) and of the Admin Test button for embedding models (it currently tests chat only; a patch needs your approval because it touches EPIC-03).
- Independent security review of the authentication code before production.
- EPIC-03: Secret Manager resolver; live tests of OpenAI, Anthropic and Gemini; its report still says NVIDIA chat was not tested live (it was, 2026-12-17); leftover disabled `PRVD_NVIDIA` entries.
- Real PDF and DOCX sample files, requested during EPIC-05.
