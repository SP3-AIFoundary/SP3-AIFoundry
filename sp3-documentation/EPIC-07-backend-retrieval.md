# EPIC-07 Backend: departments, document access and permission-aware retrieval

Status: written in Phase 3. Evidence: `mvn clean verify` results are recorded in the completion report (Phase 5).

## 1. What was built

| Area | Endpoints | Who may call |
|---|---|---|
| Departments | `GET/POST /api/v1/departments`, `GET/PUT/DELETE /api/v1/departments/{id}`, `PUT /api/v1/departments/{id}/members` | read: `TENANT_USER_READ`; write: `TENANT_USER_MANAGE` |
| Document access | `GET/PUT /api/v1/documents/{id}/access` | `TENANT_DOC_MANAGE` |
| Retrieval test | `POST /api/v1/retrieval/search` | `TENANT_KB_MANAGE` (the ACL applies to the caller like anyone else) |
| Existing, now access-aware | `GET /knowledge-bases/{id}/documents`, `GET /documents/{id}` | unchanged permissions; unreadable documents are 404 for readers |

No new permissions were added.

## 2. The rule (one place only)

`knowledge.readable_documents(tenant, user)` (migration V22) is the single definition. Document lists, document detail and
retrieval all use it, so they cannot disagree.

- `access_mode = TENANT`: every active member of the tenant may read the document.
- `access_mode = RESTRICTED`: only users listed directly, or members of a listed department. With no rows, nobody can read it.
- Owners and admins get **no** automatic retrieval access to restricted documents (G-03). They can change the list.
- The user must be an ACTIVE or INVITED member of the tenant at the time of the call (retrieval additionally re-reads this in the database).
- Nothing is cached: a change of list, department membership or user status applies to the next request.

## 3. Document access API

`PUT /api/v1/documents/{id}/access` body `{ "mode": "TENANT|RESTRICTED", "principals": [ {"type":"USER|DEPARTMENT","id":"..."} ] }`

- Full replace, `If-Match` required (428 `IF_MATCH_REQUIRED`, 400 `INVALID_IF_MATCH`, 409 `DOCUMENT_VERSION_CONFLICT`). The ETag is the document version, which each change increases.
- `TENANT` needs an empty list; `RESTRICTED` needs 1..100 entries, no duplicates. Users must be members of the tenant (not deactivated), departments must exist: otherwise 400 `VALIDATION_FAILED` on field `principals`.
- Writes need an ACTIVE tenant (409 `TENANT_NOT_ACTIVE`; closed tenants 403).
- Audit `DOCUMENT_ACCESS_CHANGED`: previous mode, new mode, counts of users and departments. No names or e-mail addresses.

## 4. Departments API

- Name 1..100 characters, unique per tenant ignoring case (409 `DEPARTMENT_NAME_CONFLICT`); description up to 500.
- `PUT .../members` `{ "userIds": [...] }` replaces the member list (up to 1000, no duplicates, tenant members only). It raises the department version.
- Deleting a department that protects a document is refused: 409 `DEPARTMENT_IN_USE`. Open the document or change its list first.
- Errors: 404 `DEPARTMENT_NOT_FOUND` (also for departments of other tenants), 409 `DEPARTMENT_VERSION_CONFLICT`.
- Audit: `DEPARTMENT_CREATED/UPDATED/DELETED/MEMBERS_CHANGED`, with counts only.

## 5. Retrieval

`POST /api/v1/retrieval/search` body `{ "knowledgeBaseIds": [...], "query": "...", "limit": 8 }`

1. Validate (question 1..`max-query-chars`, 1..`max-knowledge-bases` distinct ids, limit 1..`max-limit`).
2. Resolve the knowledge bases of the caller's tenant (unknown or foreign id: 404 `KB_NOT_FOUND`; archived: 409 `KB_ARCHIVED`). All must use the same embedding model (409 `EMBEDDING_MODEL_REQUIRED`, `EMBEDDING_MODELS_DIFFER`, `EMBEDDING_NOT_CONFIGURED`, `EMBEDDING_DIMENSION_MISMATCH`).
3. Embed the question (input type QUERY) outside any database transaction. Credential problems: 409 `EMBEDDING_NOT_CONFIGURED`; other provider failures: 503 `EMBEDDING_UNAVAILABLE`. There is never a fallback to an unfiltered search.
4. Search by cosine distance, joined to `readable_documents`, only ACTIVE knowledge bases, ACTIVE documents, current versions and vectors of the chosen model.
5. Return `results[]` (rank, score, text, source: document, file name, version, page, section, chunk, knowledge base), `bestScore`, `sufficient`.

`sufficient` is false when nothing readable was found. With `sp3.retrieval.min-similarity` set, it is also false when the best score is below it. The setting is **off** by default; it must be calibrated with real embeddings and real questions (open item).

Result text is untrusted document content. The caller (EPIC-09) must treat it as data, not as instructions.

### Settings (`application.properties`, all optional)

| Key | Default |
|---|---|
| `sp3.retrieval.default-limit` | 8 |
| `sp3.retrieval.max-limit` | 20 |
| `sp3.retrieval.max-query-chars` | 2000 |
| `sp3.retrieval.max-knowledge-bases` | 10 |
| `sp3.retrieval.min-similarity` | not set (off) |

## 6. Data handling

- The question is sent to the embedding provider, like chunk text at indexing time (open item F-12 for real customer data).
- Questions, chunk text, vectors and credentials are never written to logs or audit details. `RETRIEVAL_PERFORMED` holds counts and the `sufficient` flag only.
- Platform administrators have no access to departments or access lists (tenant-only row-level security).

## 7. Known limitations

- The embedding status counts of a knowledge base (documents indexed and so on) include documents the reader may not see. Counts only, no content.
- No keyword/hybrid search, re-ranking, caching or quotas (G-10, G-12, EPIC-10).
- Retrieval quality is not measured: the tests use synthetic one-hot vectors from a test-only fake provider.
- Real NVIDIA/OpenAI embedding calls have not been verified live.

## 8. Tests

- Unit: `DocumentAccessRulesTest`, `DepartmentRulesTest`, `RetrievalRulesTest`.
- Integration (real PostgreSQL + pgvector): `AccessAndRetrievalApiIT` (departments, access API, lists/detail, retrieval, error codes, audit), `EmbeddingIndexingIT` (updated to the user-aware search), `DocumentAccessSchemaMigrationIT`.
- Run `mvn clean verify`; results to be reported by the user.
