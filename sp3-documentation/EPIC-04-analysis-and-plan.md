# EPIC-04 Knowledge-base management: Phase 1 analysis and plan

Status: **analysis only. No code, migration or configuration has been changed. Waiting for approval and answers (section 5).**

Sources: `FUNCTIONAL_REQUIREMENTS.md` section 4 (FR-KB-001, FR-KB-002), `DATABASE.md` (`knowledge`), `DATABASE_DDL_STARTER.md` (`knowledge.knowledge_bases`),
`API_SPECIFICATION_STARTER.md` (create knowledge base), `API_AND_DEPENDENCIES.md`, `UI_SCREEN_SPECIFICATIONS.md` (Customer AI Studio: Knowledge Bases),
`MODULE_INDEX.md`, `SECURITY_AND_GOVERNANCE.md`, `AI_RAG_DESIGN.md`, `FUNCTIONAL_FLOWS.md`, and the finished EPIC-01 to EPIC-03 code.

The documents give no scope list or acceptance criteria beyond the two requirements, the table starter, one starter API and one screen line. Section 1 is derived from them; please confirm.

## 1. Requirements

| ID | Requirement | Source |
|---|---|---|
| R-01 | Customer administrators create, update and archive knowledge bases | FR-KB-001 |
| R-02 | A tenant may keep several knowledge bases | FR-KB-002 |
| R-03 | Table `knowledge.knowledge_bases` (id, tenant, name, description, status, created_by, created_at); name unique per tenant; `(tenant_id, kb_id)` unique so later tables can reference it with the tenant | DATABASE_DDL_STARTER |
| R-04 | `POST /api/v1/knowledge-bases` (name, description) returns `knowledgeBaseId`, name, `status` ACTIVE, `createdAt`; `GET /knowledge-bases` lists | API starter |
| R-05 | Screen "Knowledge Bases": create, edit, archive and inspect | UI spec, Customer AI Studio |
| R-06 | Everything is tenant-scoped; the tenant comes only from the verified token | Standards, MODULE_INDEX s4 |
| R-07 | Later epics depend on it: documents join a KB (EPIC-05), retrieval searches only active associated KBs and never archived content (EPIC-07), assistants reference KBs (EPIC-08) | FR-RAG-003, Security, Flows |

Out of scope per the documents: documents, upload and ingestion (EPIC-05), embeddings and chunks (EPIC-06), retrieval and document ACLs (EPIC-07), assistant association (EPIC-08), usage and quotas (EPIC-10).

## 2. What exists and what is missing

| Item | Effect |
|---|---|
| Tenant-from-token, `CallerContext`, `RlsContext`, `AuditRecorder`, error contract, ETag and `If-Match`, `PageResponse`, `TransactionTemplate` pattern (EPIC-01 to 03) | Reused unchanged |
| Permissions are rows in `identity.permissions` granted to system roles by migration; row-level security is by tenant setting (V10) | New permissions and policies are new migration rows (decision C-03) |
| Tenant statuses PENDING, ACTIVE, SUSPENDED, CLOSED | Rules for each needed (C-07) |
| `knowledge` schema | Does not exist yet (V1 creates only the platform schemas); V14 creates it. A correction to the first version of this document, which said V1 created it |
| **No customer-facing UI exists.** Only the platform admin UI. "Knowledge Bases" is a Customer AI Studio screen | Major decision C-02 |
| `MODULE_INDEX.md` proposes a separate Knowledge Service | Decision C-01 |

## 3. Proposed design (nothing built)

**Where it lives:** a `knowledge` package in the existing service, like `aimodel` was (C-01).

**Table** `knowledge.knowledge_bases`: `kb_id`, `tenant_id` (FK to tenants), `name`, `description`, `status` (ACTIVE or ARCHIVED), `created_by`, `created_at`, `updated_by`, `updated_at`, `archived_by`, `archived_at`, `version` (optimistic lock). Unique `(tenant_id, kb_id)`. A unique index on `(tenant_id, lower(name))` (C-05). CHECKs on status, name length and "archived columns set only when ARCHIVED". A trigger keeps `tenant_id`, `kb_id`, `created_by`, `created_at` immutable.

**Security in the database:** row-level security forced on the table: a tenant user reads and writes only rows of the tenant in the transaction setting; the runtime role gets SELECT, INSERT and UPDATE, **never DELETE** (archive only).

**API** (`/api/v1`, standard errors, ETag on reads, `If-Match` on changes):

| Method and path | Permission | Notes |
|---|---|---|
| GET `/knowledge-bases?status&q&page&size` | TENANT_KB_READ | default status ACTIVE |
| POST `/knowledge-bases` | TENANT_KB_MANAGE | 201; 409 `KB_NAME_CONFLICT`; tenant must be ACTIVE |
| GET `/knowledge-bases/{id}` | TENANT_KB_READ | 404 for another tenant's id (never 403) |
| PATCH `/knowledge-bases/{id}` | TENANT_KB_MANAGE | name and description; not when ARCHIVED |
| POST `/knowledge-bases/{id}/archive` and `/restore` | TENANT_KB_MANAGE | restore needs the name still free |

Responses do not include document counts until documents exist (C-12). Audit events: `KB_CREATED`, `KB_UPDATED`, `KB_ARCHIVED`, `KB_RESTORED`, with names never repeated in free text beyond the resource id.

**Screens** (C-02): Knowledge Bases list (search, status filter, pagination, empty, loading, error), create and edit form, archive and restore with confirmation, and a detail view that says plainly that documents arrive with EPIC-05.

**Tests:** migration IT (constraints, triggers, row-level security, no DELETE), API IT (permission matrix for all five roles, tenant isolation including guessed ids, name rules, versions, archive and restore, suspended and closed tenants, audit), unit tests for validation, front-end specs for every state.

## 4. Phases
1. This analysis. 2. Database (V14 to V16: table, permissions, grants and row-level security) with a migration IT. 3. Backend. 4. Angular. 5. Verification, completion report, API spec.

## 5. Decisions needed (recommended default first; "approve with recommended defaults" is a valid answer)

| ID | Question | Recommended | Alternatives |
|---|---|---|---|
| C-01 | Where does the code live? | A `knowledge` package inside the existing service (as with models); split into `sp3-knowledge-service` when EPIC-05 needs asynchronous ingestion | A separate service now: more setup, a second deployable and its own auth wiring |
| C-02 | Where does the UI go? The documented home is the Customer AI Studio, which does not exist | Create the `sp3-customer-studio-ui` Angular app: sign-in (including tenant choice), a small shell, and the Knowledge Bases screens. Every later customer epic (documents, assistants, chat) needs it anyway. This is larger than the epic's own screens | (b) Platform admin UI only: a read-only "Knowledge bases" tab on the tenant page. Cheap, but admins of a customer could never manage their own KBs. (c) Backend only, UI later |
| C-03 | Permissions | `TENANT_KB_READ` to owner, admin, member and reviewer (names and descriptions only; document-level access is EPIC-07). `TENANT_KB_MANAGE` to owner and admin. Nothing for platform administrators | Add `PLATFORM_TENANT_KB_READ` so operators can see a tenant's KBs for support; or limit reading to owner and admin |
| C-04 | Lifecycle | ACTIVE and ARCHIVED; archive is reversible with restore; no hard delete ever | Archive only, no restore; or add a purge later (EPIC-11) |
| C-05 | Name uniqueness | Case-insensitive per tenant across active **and** archived KBs, so a restore can never collide | Unique among active only (restore may then be refused) |
| C-06 | Effect of archiving | KB cannot be edited; excluded from lists by default; later epics must refuse uploads to it and exclude it from retrieval and assistant configuration | Cascade-archive its documents (EPIC-05 decides) |
| C-07 | Tenant status rules | Create, edit, archive and restore only while the tenant is ACTIVE. Reading is allowed unless CLOSED | Also allow edits while SUSPENDED; or no reading when SUSPENDED |
| C-08 | Field limits | Name 1 to 200 characters after trimming, no control characters; description up to 2000 characters, optional. No per-tenant limit on the number of KBs | A ceiling (for example 50) now, or leave limits to EPIC-10 quotas |
| C-09 | Settings per KB (chunk size, embedding model, retention) | None now; EPIC-06 adds an embedding profile when it is designed | Add a validated `config_json` placeholder now |
| C-10 | Who sees which KB | Every user of the tenant with TENANT_KB_READ sees all of the tenant's KBs. The documents define no KB-level or department-level access | Restrict KBs by department (the `identity` schema has departments); needs a design |
| C-11 | Concurrency | ETag and `If-Match`, as everywhere else | none |
| C-12 | Document counts on KB screens | Omitted until documents exist; no placeholder number | Return 0 now and change later |

## 6. Assumptions (stated, not decided)
- The identifier is called `knowledgeBaseId` in the API, as in the starter, and `kb_id` in the database.
- Names are compared after trimming and Unicode normalisation (NFC).
- Existing role definitions are unchanged; a tenant member's rights beyond reading KBs are decided in EPIC-05 and later.

## 7. Risks
- C-02 (a) adds a whole application. Sign-in for tenants with several memberships, session handling and a shell must be built and tested; I would reuse the admin UI's patterns, but it is real work and will be delivered as its own patches.
- Without a customer UI, KBs can only be exercised through the API or the admin UI.
- Choosing C-01 now keeps the split into a separate service possible: the package will not use Platform Core internals beyond the shared ports.
