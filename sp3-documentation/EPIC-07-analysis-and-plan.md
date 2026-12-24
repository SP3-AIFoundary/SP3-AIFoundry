# EPIC-07 Permission-aware retrieval: Phase 1 analysis and plan

Status: analysis only. Nothing is built. Section 5 lists the decisions with my default first. **Business rules about who may see which document are yours to decide** (the documents say "define document ACL semantics before implementation"); my defaults are proposals, not facts. Items marked **needs you** cannot be decided by me.

Sources: consolidated documentation (FR-RAG-003, FR-RAG-004, FR-RAG-006, FR-RAG-007, FR-RAG-008, FR-AST-005, "Retrieval flow", "Document-level security", the ACL test case, risks O-009, the data model with `departments`, `user_departments`, `document_acl`, and the note "add ACL tables and define principal semantics before enabling department/document restrictions").

## 1. Requirements
| # | Requirement | Source |
|---|---|---|
| R-01 | Retrieve relevant chunks from the knowledge bases that are given (an assistant's, from EPIC-08 on) | FR-RAG-003 |
| R-02 | Tenant, knowledge-base, document and user permissions are applied **inside** the retrieval query, not afterwards | FR-RAG-004, doc security s4 |
| R-03 | Document ACL: tenant-wide, department-restricted and user-restricted documents | ACL test case, data model |
| R-04 | Fail closed: if permissions cannot be resolved, return nothing and an error, never unfiltered results | doc security s4 |
| R-05 | Archived or deleted documents, archived knowledge bases and old versions are never retrieved | FR-DOC-008 |
| R-06 | ACL changes take effect immediately; no cache that outlives an ACL change | doc security s4 |
| R-07 | Insufficient evidence is reported so that the caller can abstain | FR-RAG-006 |
| R-08 | Each result carries a source reference (document, version, page, section) | FR-RAG-007 |
| R-09 | Document text is untrusted data | FR-RAG-008 |
| R-10 | The user's question is embedded with the same model as the knowledge base | EPIC-06 |
| R-11 | No cross-tenant access, including guessed ids | standing rule |

**Not this epic:** the assistant, the chat, the prompt and the call to the language model (EPIC-08, EPIC-09; FR-RAG-005 and the injection-resistant prompt of FR-RAG-008 live there), download of originals (E-14), usage billing (EPIC-10).

## 2. What exists and what is missing
| Exists | Missing |
|---|---|
| `ChunkSearchRepository.nearest`: exact cosine search with tenant, ACTIVE knowledge base, ACTIVE document and current-version filters in the SQL (EPIC-06) | The user filter: no `document_acl` table, no departments, no way to restrict a document |
| `ModelGateway.embed` with `InputType.QUERY` (EPIC-06) | Query embedding for a knowledge base's own model, tenant check, one model per search |
| Every request re-reads the user, tenant and permissions from the database (`IdentityJwtConverter`); a deactivated user is rejected on the next request | A retrieval service and any retrieval endpoint |
| Permissions `TENANT_DOC_READ`, `TENANT_KB_READ`, `TENANT_KB_MANAGE`, `TENANT_USER_MANAGE` | Departments and memberships (the data model lists `departments`, `user_departments`; EPIC-02 built users and roles only) |
| Today **every tenant member with TENANT_DOC_READ sees every document of every knowledge base** | Any per-document restriction, in lists, detail or retrieval |

## 3. Risks that need your attention first
1. **This epic is the data-leak boundary.** A mistake here shows a user text they must not see. The plan therefore puts the rule in one SQL predicate, tests it with at least two tenants, three roles and mixed ACLs, and adds a test that fails when a filter is missing. I will state clearly in the completion report that no independent security review has happened.
2. **Departments do not exist.** "Department-restricted" cannot be built without them: tables, a way to create them and add members, and screens. That is real scope (default G-01 includes it, Studio screens kept small).
3. **ACL meaning is a business rule.** Does "restricted" mean only the listed people, or can owners and admins always see it? Does a member who may not read a document still see its name in the list? The documents do not say. See G-02 to G-05.
4. **Retrieval quality cannot be judged yet.** NVIDIA's hosted chat model is degraded today and no real embedding call has been verified live. Tests use synthetic vectors. A similarity threshold chosen without real data is a guess (G-09).
5. **Existing documents must keep working.** A document with no ACL rows must behave as today (visible to the whole tenant) so nothing disappears after the migration.
6. **The question text goes to the embedding provider** (same as F-12 for chunks). It is never logged or audited.

## 4. Proposed design (nothing built)
**ACL model (G-01, G-02).** Table `knowledge.document_acl(acl_id, tenant_id, document_id, principal_type USER or DEPARTMENT, principal_id, permission READ, created_by, created_at)`, tenant-keyed and under row-level security. Rule: a document with **no** rows is visible to the whole tenant (as today); a document with rows is visible **only** to the listed users, to members of the listed departments, and (G-03) to nobody else. No deny rules. One permission, READ; managing stays with `TENANT_DOC_MANAGE`.

**Departments (G-01).** `identity.departments(department_id, tenant_id, name)` and `identity.user_departments(tenant_id, user_id, department_id)`, with API and a small Studio screen to create departments and add or remove members (permission `TENANT_USER_MANAGE`, no new permission). A user's departments are read from the database at query time.

**One predicate.** The search query gets `AND (NOT EXISTS (SELECT 1 FROM knowledge.document_acl a WHERE a.tenant_id = e.tenant_id AND a.document_id = e.document_id) OR EXISTS (SELECT 1 FROM knowledge.document_acl a WHERE ... AND ((a.principal_type = 'USER' AND a.principal_id = :user) OR (a.principal_type = 'DEPARTMENT' AND a.principal_id IN (:departments)))))`. The user id comes from the token; the departments are loaded from the database in the same transaction. Evaluated per query, so no cache can go stale (R-06). The same predicate is reused for the document list and detail (G-04), so the two cannot disagree.

**Retrieval service (internal Java API).** `RetrievalService.retrieve(caller, knowledgeBaseIds, queryText, options)`: validates that every knowledge base belongs to the tenant and is ACTIVE (unknown or foreign id: same "not found" answer), requires all listed bases to use the **same** embedding model (otherwise a clear error; vectors of different models cannot be compared), embeds the question with `InputType.QUERY`, runs the search with the predicate, applies the limit and returns `Evidence(chunks with source reference, bestScore, sufficient)`. Any failure to resolve the user, departments or model returns an error, never an unfiltered search (R-04). EPIC-09 calls this service.

**Retrieval test endpoint (G-07).** `POST /api/v1/retrieval/search` with `{knowledgeBaseIds, query, limit}` so the feature is testable and demonstrable before assistants exist. Default: owners and admins only (`TENANT_KB_MANAGE`), and the ACL applies to them like anyone else. Response: results with text, score and source reference; `sufficient`. No vectors, no storage keys.

**Source reference (R-08).** `documentId, fileName, versionNumber, pageNumber, sectionPath, chunkId, knowledgeBaseId`.

**Insufficient evidence (R-07, G-09).** `sufficient=false` when no authorised chunk is found, or when the best similarity is below a configurable minimum. The minimum cannot be chosen sensibly without real embeddings and example questions; default: only "no authorised chunks" abstains until it is measured, setting exists (`sp3.retrieval.min-similarity`) and EPIC-08 makes it per assistant.

**Limits.** Default 8 chunks, at most 20; question at most 2000 characters; at most 10 knowledge bases per call.

**Audit.** `RETRIEVAL_PERFORMED` with counts only (number of bases, results, whether it abstained). Never the question, text or scores per chunk. `DOCUMENT_ACCESS_CHANGED` and `DEPARTMENT_*` events for changes.

**Security.** Tenant from the token only. All new tables under tenant row-level security. Chunk text in responses is the same data the user may already read. Document text is returned as data; prompt assembly with delimiters and injection tests are EPIC-09.

## 5. Decisions (my default is the first option; reply "approve defaults" or list changes)
| # | Decision | Default | Alternatives |
|---|---|---|---|
| G-01 | Who can a document be restricted to | Individual users **and** departments (build departments, membership API and a small Studio screen) | Users only now, departments later (smaller; the documents' ACL test case then cannot be fully shown) |
| G-02 | Meaning of "no ACL rows" and "has rows" | No rows: whole tenant (today's behaviour). Rows: only the listed users and department members | Restricted is the default for new uploads (safer, but changes how uploads work today) |
| G-03 | Do owners and admins see restricted documents they are not listed on | **No** in retrieval (they get the same answers as anyone); yes for managing (they can change the ACL) | Always yes (simpler, but an admin's chat could reveal text a restricted group was meant to keep to themselves) |
| G-04 | Restricted documents in lists and detail | Hidden from users who may not read them; people with `TENANT_DOC_MANAGE` still see them in the management list | Name visible to all, content not |
| G-05 | ACL permissions | READ only | READ and MANAGE per document |
| G-06 | Who sets the ACL | `TENANT_DOC_MANAGE`, `PUT /documents/{id}/access` with If-Match, full replace, audited | Per-principal add and remove calls |
| G-07 | Retrieval endpoint now | `POST /retrieval/search` for `TENANT_KB_MANAGE` holders, ACL applies to them | No endpoint until EPIC-09 (nothing to demo) |
| G-08 | Failure handling | Fail closed (error, no results) | none |
| G-09 | Evidence threshold | Setting exists, default off; abstain only when no authorised chunk. Calibrate with real embeddings and example questions | Fixed threshold now (a guess) |
| G-10 | Hybrid keyword search and reranking (O-009) | Not in this epic; vector search only; measure first | Add keyword (trigram or full text) now |
| G-11 | Knowledge-base level restriction | None in this epic: a base is reachable by everyone in the tenant who reads bases; the assistant's base list (EPIC-08) and the document ACL are the two gates | A per-base ACL now |
| G-12 | Caching | None | Short cache with invalidation (not needed now) |

## 6. Phases
1. This analysis. 2. Database: `departments`, `user_departments`, `document_acl`, grants, row-level security, migration IT, SQL checks. 3. Backend: departments API, document access API, the predicate in lists and search, `RetrievalService`, the search endpoint, audit; unit and integration tests (two tenants, three roles, mixed ACLs, fail-closed, archived and old versions, wrong-model bases). 4. Customer Studio: departments screen, "who can see this" on the document page, retrieval test screen. 5. Verification, completion report, API spec.

## 7. Before Phase 2 I need from you
- **"Approve defaults"**, or the changes you want to G-01 to G-12. G-02, G-03 and G-04 are the ones that matter most; please read them.
- Optional but valuable: five to ten real example questions with the document that answers each, for calibrating G-09 later.
