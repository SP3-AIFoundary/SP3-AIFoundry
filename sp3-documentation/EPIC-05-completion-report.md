# EPIC-05 completion report: document upload and ingestion

Status: **backend and database verified by your runs (`mvn clean verify` all green); Customer Studio screens built but their `npm test` / `npm run build` results have not been reported to me.** Read section 2.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| FR-DOC-001 upload PDF, DOCX, TXT, Markdown | Done (API and Studio). One file per upload | `DocumentController`, `FileTypeDetector`, documents section in Studio |
| FR-DOC-002 size and type limits | Done: signature check, 25 MB default, enforced while streaming | `FileTypeDetector`, `DocumentConfig` |
| FR-DOC-003 safe storage | Done for local disk (local profile only). Others get 503 `STORAGE_NOT_CONFIGURED`. Keys are random and never exposed | `DocumentStorage` adapters |
| FR-DOC-004 virus scanning hook | Interface only; the default scanner marks versions `NOT_SCANNED` | `MalwareScanner` |
| FR-DOC-005 versions | Done: new version becomes current, old ones kept | `DocumentService`, V17 |
| FR-DOC-006 processing status and retry | Done: queue, leases, backoff, manual retry, history | V17-V19, `IngestionWorker`, `IngestionProcessor` |
| FR-DOC-007 archive and restore | Done, reversible, nothing deleted | API, Studio |
| FR-DOC-008 audit | Done, without file names or content | `DocumentService`, `IngestionProcessor` |
| FR-RAG-001 text extraction and chunking | Done (text part): per page or section, about 1000 characters, 150 overlap | extractors, `TextChunker` |
| Embeddings, INDEXED status, search | **Not in this epic**: EPIC-06 | |
| Tenant isolation | Tenant from the token only, composite tenant keys and row-level security | `CallerContext`, V17, V19 |

## 2. Evidence
- **Database (V17-V19):** 93 SQL checks passed on PostgreSQL 16 in my sandbox. Your `mvn clean verify` after the phase 2 patch ran 130 tests with one failure, a wrong fixture in my test (`claimJob`); fixed, then you reported all green.
- **Backend:** your first `mvn clean verify` ran 146 tests with 3 failures and 6 errors. Cause: a real bug (new versions were not made current) plus an ambiguous column in one test query. Fixed in `phase3-fix-1`; you then reported all green. PDFBox, POI and Spring code were first compiled on your machine; I could only run the chunker, name rules, type detection, text extraction and local storage on their own.
- **Customer Studio:** prettier parse checks only. **`npm test` and `npm run build` have not been reported to me; treat the screens as unverified.** I expect a few small mismatches and will fix them from your output.
- Tests written: `DocumentSchemaMigrationIT`, `DocumentRulesTest` (unit), `DocumentApiIT` (permissions, all four types, validation, size, quota, duplicates, versions, archive and restore, failures, retry, transient failures, isolation, tenant state, audit); Studio specs for text helpers, API client, documents section and detail page.
- Not tested anywhere: Studio against a running service in a browser; real PDF and DOCX files from users (only generated ones; I asked for samples); virus scanning; screen-reader accessibility; load and concurrency; an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V17__documents_and_ingestion.sql`, `V18__document_permissions.sql`, `V19__document_grants_and_row_level_security.sql` |
| Backend | `sp3-platform-service/.../platform/document/` (about 30 classes) |
| Customer Studio | `sp3-customer-studio-ui/src/app/features/documents/` and changes to the knowledge-base page, routes, styles, test helpers |
| API spec | `EPIC-05-api-spec.md` |
| Other docs | `EPIC-05-analysis-and-plan.md`, `EPIC-05-decisions-and-database.md`, `EPIC-05-backend-documents.md`, `EPIC-05-customer-studio-ui.md` |
| Patches (in order) | phase1 analysis, `phase2-database`, `phase2-test-fix`, `phase3-backend`, `phase3-fix-1`, `phase4-customer-studio-documents`, `phase5-docs` |

### File list
- Database: 3 migrations; `DocumentSchemaMigrationIT` (new); `IdentitySchemaMigrationIT` (permission counts); `UserManagementApiIT` (members and reviewers now also hold `TENANT_DOC_READ`).
- Backend (new): package `document` with settings, names, type detection, extractors (text, PDF, DOCX), chunker, storage and scanner interfaces and adapters, repository, service, controller, worker and processor; `DocumentRulesTest`, `DocumentApiIT`.
- Backend (changed): `pom.xml` (PDFBox 3.0.5, POI 5.4.1), `ApiException` (413), `GlobalExceptionHandler` (multipart errors, `FILE_TOO_LARGE`), `application-local.properties` (`sp3.documents.local-storage-dir`), `.gitignore` (`local-documents/`).
- Customer Studio (new, 14 files): models, API client, text helpers, test factories, processing badge, documents section, document detail page, four spec files, plus the page templates. (changed, 6): `app.routes.ts`, `kb-detail.page` (ts, html, spec), `styles.css`, `testing/helpers.ts`.
- Nothing in EPIC-01 to EPIC-04 production code was changed except the knowledge-base page placeholder, which this epic was meant to replace.

## 4. Known limitations
1. No OCR: scanned PDFs fail with `NO_TEXT_EXTRACTED`. DOCX pages are not numbered.
2. Virus scanning is off by default; versions are `NOT_SCANNED`.
3. Only local-disk storage (local profile). No cloud storage adapter yet.
4. No download of originals (E-14), one file per upload, no delete.
5. The quota can be exceeded by one file when two uploads into different knowledge bases of one tenant run in parallel.
6. A crashed worker's job that had used all attempts is closed by the database without an `INGESTION_FAILED` audit entry.
7. Documents of a suspended tenant keep being processed; new uploads are refused. Archiving does not cancel a job already queued.
8. Studio refreshes by polling every 3 s while something is processing; no push updates.
9. Chunks are stored but not visible in any screen or API.

## 5. Decisions
E-01 to E-14 approved by you ("recommended defaults"). Small decisions taken during the build, easy to change: retry is guarded by state, not by `If-Match`; the duplicate check looks at current versions only; file names are unique per knowledge base ignoring case; the quota counts all documents and versions, archived included. Open from earlier: **C-13** (tenant choice at sign-in) and **C-14** (invitation link per user type); neither blocks anything.

## 6. Setup
- Backend, local profile: `sp3.documents.local-storage-dir=local-documents` is already in `application-local.properties`. Flyway applies V17-V19 on start. The ingestion worker starts with the service (`sp3.documents.worker-enabled`, default true).
- Outside the local profile the service starts but uploads return 503 until a storage adapter exists.
- Spring's `spring.servlet.multipart.*` settings no longer apply; use `sp3.documents.max-file-bytes`.
- Integration tests: set `SP3_TEST_PG_URL`, `SP3_TEST_PG_USER`, `SP3_TEST_PG_PASSWORD` before `mvn clean verify`.
- Customer Studio: `cd sp3-customer-studio-ui && npm install && npm test && npm run build && npm start` (http://localhost:4201). To try it: sign in as a tenant owner or admin, open a knowledge base, upload a PDF, DOCX, TXT or Markdown file and watch it go from Queued to Ready.

## 7. Still outstanding from earlier
- **Rotate the database password that is in git history.**
- Independent security review of the authentication code before production.
- EPIC-03: Secret Manager resolver; live tests of OpenAI, Anthropic and Gemini; its completion report still says NVIDIA was not tested live (it was, 2026-12-17, ok in 1660 ms); leftover disabled `PRVD_NVIDIA` entries (harmless).
- EPIC-04 completion report still says "not yet verified"; the builds have since been green.
