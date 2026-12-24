# EPIC-08 API specification: assistants

Base path `/api/v1/assistants`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controllers; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant parameter: the tenant is the one in the verified token. Tenant ids, user ids and headers sent by a caller are ignored.
Changes use `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 `ASSISTANT_VERSION_CONFLICT` if stale). Reads and changes return the new version as `ETag` and in `summary.version`.

## Endpoints
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/?status&q&page&size` | TENANT_ASSISTANT_MANAGE | status OPEN (default), DRAFT, PUBLISHED, ARCHIVED, ALL; q = name contains; size 1..100 | 200 page of `AssistantSummary`, sorted by name | 400 |
| GET `/available` | TENANT_ASSISTANT_USE | | 200 list of `AvailableAssistant` (published, allowed for the caller, never archived) | |
| GET `/access-options` | TENANT_ASSISTANT_MANAGE | | 200 list of `RoleOption` | |
| POST `/` | MANAGE | `{name, description?}` | 201 + `Location` + ETag: `AssistantDetail` | 400 `VALIDATION_FAILED`; 409 `ASSISTANT_NAME_CONFLICT`, `ASSISTANT_LIMIT_REACHED`, `TENANT_NOT_ACTIVE` |
| GET `/{id}` | MANAGE | | 200 + ETag: `AssistantDetail` | 404 `ASSISTANT_NOT_FOUND` (also another tenant's id) |
| PUT `/{id}` | MANAGE | `UpdateAssistantRequest` (whole draft), If-Match | 200 + ETag; no change when nothing differs; creates the draft from the live version if none | 400; 404; 409 `ASSISTANT_NAME_CONFLICT`, `ASSISTANT_VERSION_CONFLICT`, `ASSISTANT_ARCHIVED`, `TENANT_NOT_ACTIVE` |
| POST `/{id}/publish` | MANAGE | If-Match | 200 + ETag | 409 `ASSISTANT_NO_DRAFT`, `ASSISTANT_NOT_READY` (with `details`, one per blocker), `ASSISTANT_ARCHIVED`, `ASSISTANT_VERSION_CONFLICT` |
| POST `/{id}/archive`, `/restore` | MANAGE | If-Match | 200 + ETag | 409 `ASSISTANT_ALREADY_ARCHIVED`, `ASSISTANT_NOT_ARCHIVED`, `ASSISTANT_VERSION_CONFLICT` |
| GET `/{id}/versions` | MANAGE | | 200 list of `VersionSummary`, newest first | 404 |
| GET `/{id}/versions/{n}` | MANAGE | | 200 `VersionResponse` | 404 `ASSISTANT_VERSION_NOT_FOUND` |
| POST `/{id}/versions/{n}/copy-to-draft` | MANAGE | If-Match | 200 + ETag | 404; 409 `ASSISTANT_VERSION_IS_DRAFT`, `ASSISTANT_ARCHIVED`, `ASSISTANT_VERSION_CONFLICT` |
| GET `/{id}/access` | MANAGE | | 200 + ETag: `AccessResponse` | 404 |
| PUT `/{id}/access` | MANAGE | `{mode: ALL or RESTRICTED, principals[{type: ROLE or DEPARTMENT, id}]}`, If-Match | 200 + new ETag | 400 `VALIDATION_FAILED` (field `principals`: ALL with entries, RESTRICTED with none, more than 50, duplicates, unknown role or department); 404; 409 `ASSISTANT_ARCHIVED`, `ASSISTANT_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| POST `/{id}/playground/search` | MANAGE | `{query (1..2000), source? DRAFT or PUBLISHED}` | 200: `PlaygroundResponse` | 400; 409 `ASSISTANT_NO_DRAFT`, `ASSISTANT_NOT_PUBLISHED`, `ASSISTANT_HAS_NO_KNOWLEDGE_BASES`, `ASSISTANT_ARCHIVED`, and the retrieval errors of EPIC-07; 503 `EMBEDDING_UNAVAILABLE` |

## Fields
- **AssistantSummary:** `assistantId, name, description, status (DRAFT, PUBLISHED, ARCHIVED), accessMode, currentVersionNumber, hasDraft, needsAttention, createdAt, updatedAt, archivedAt, version`.
- **AssistantDetail:** `summary, published, draft, draftIssues[], publishedIssues[]`. **Issue:** `code, field, message`.
- **VersionResponse:** `versionId, versionNumber, state (DRAFT, PUBLISHED, SUPERSEDED), instructions, model{modelId, displayName, providerCode, available}, maxOutputTokens, temperature, retrievalLimit, minSimilarity, abstainMessage, knowledgeBases[{knowledgeBaseId, name, status}], createdAt, updatedAt, publishedAt`.
- **UpdateAssistantRequest:** `name, description, instructions, modelId, maxOutputTokens (1..100000), temperature (0..1, 2 decimals), retrievalLimit (1..20, default 8), minSimilarity (0..1, 3 decimals), abstainMessage (500), knowledgeBaseIds (0..10)`. Fields left out are cleared.
- **AvailableAssistant:** `assistantId, name, description, ready`. No configuration, no instructions.
- **PlaygroundResponse:** `assistantId, versionNumber, state, results[], bestScore, sufficient, abstainMessage`.

## Rules
- Publish needs instructions, an enabled chat model, and 1..10 ACTIVE knowledge bases that share one usable embedding model. Readiness codes: INSTRUCTIONS_REQUIRED, MODEL_REQUIRED, MODEL_UNAVAILABLE, KNOWLEDGE_BASES_REQUIRED, KB_ARCHIVED, KB_NO_EMBEDDING_MODEL, EMBEDDING_MODEL_UNAVAILABLE, KB_EMBEDDING_MODELS_DIFFER.
- Publishing makes the old live version SUPERSEDED, then the draft PUBLISHED. Published and superseded versions never change.
- `needsAttention` is true when the live version has any readiness issue; `/available` then reports `ready=false`.
- Access: ALL means every tenant member who holds TENANT_ASSISTANT_USE; RESTRICTED means members with a listed role or in a listed department. Owners and admins get no automatic use of a restricted assistant.
- The playground runs the EPIC-07 retrieval as the caller, so only documents the caller may read are used.
- A department named in an access list cannot be deleted (`DEPARTMENT_IN_USE`).

## Audit
ASSISTANT_CREATED, ASSISTANT_UPDATED (changed field names, draftCreated), ASSISTANT_PUBLISHED, ASSISTANT_ARCHIVED, ASSISTANT_RESTORED, ASSISTANT_ACCESS_CHANGED (previous mode, mode, counts of roles and departments), ASSISTANT_PLAYGROUND_USED (version, state, counts, `sufficient`). Instructions, questions, passage text, vectors and credentials are never audited or logged.

## Permissions
New: `TENANT_ASSISTANT_MANAGE` (owner, admin) and `TENANT_ASSISTANT_USE` (owner, admin, member, reviewer). Platform administrators have no access to assistants (tenant-only row-level security).
