# EPIC-08 Phase 3: Assistant backend

Package `com.sp3.foundry.platform.assistant`. Base path `/api/v1/assistants`. The tenant always comes from the verified token; a browser-supplied tenant id is never used.

## Permissions
| Permission | Held by | Used for |
|---|---|---|
| `TENANT_ASSISTANT_MANAGE` | tenant owner, admin | everything except `GET /available` |
| `TENANT_ASSISTANT_USE` | owner, admin, member, reviewer | `GET /available` |

## Endpoints
| Method and path | Purpose |
|---|---|
| `GET /` | list (filter `status` = OPEN, DRAFT, PUBLISHED, ARCHIVED, ALL; `q` name search; paging) |
| `GET /available` | assistants the caller may use (published, ready, allowed by access policy); id, name, description, ready only |
| `GET /access-options` | tenant roles with their ids (the ids an access policy needs); departments come from `GET /api/v1/departments` |
| `GET /{id}` | detail with live version, draft, and the issues of each |
| `POST /` | create (name, description); 201, `Location`, `ETag` |
| `PUT /{id}` | replace name, description and the whole draft; needs `If-Match`; creates a draft from the live version if none exists; no-op when nothing changed |
| `POST /{id}/publish` | the draft becomes the live version; the old live version becomes SUPERSEDED |
| `POST /{id}/archive`, `/restore` | reversible archive |
| `GET /{id}/versions`, `GET /{id}/versions/{n}` | version history and detail |
| `POST /{id}/versions/{n}/copy-to-draft` | replace the draft with a copy of an older version |
| `GET /{id}/access`, `PUT /{id}/access` | access policy: ALL, or RESTRICTED to 1..50 ROLE / DEPARTMENT principals |
| `POST /{id}/playground/search` | retrieval preview only (no chat model call), source DRAFT or PUBLISHED |

Mutations use `If-Match` with the assistant ETag (`"<version>"`): 428 `IF_MATCH_REQUIRED`, 400 `INVALID_IF_MATCH`, 409 `ASSISTANT_VERSION_CONFLICT`.

## Rules
- Name 1..100 characters, unique per tenant ignoring case; description at most 500; instructions plain text at most 4000; abstain message at most 500.
- Temperature 0..1 (2 decimals), min similarity 0..1 (3 decimals), retrieval limit 1..20 (default 8), max output tokens 1..100000, 0..10 distinct knowledge bases.
- Publish needs: instructions, an enabled chat model, 1..10 ACTIVE knowledge bases that all use the same, usable embedding model. Blockers are returned as 409 `ASSISTANT_NOT_READY` with one `details` entry per issue (`code` is in the readiness list below).
- Readiness codes: INSTRUCTIONS_REQUIRED, MODEL_REQUIRED, MODEL_UNAVAILABLE, KNOWLEDGE_BASES_REQUIRED, KB_ARCHIVED, KB_NO_EMBEDDING_MODEL, EMBEDDING_MODEL_UNAVAILABLE, KB_EMBEDDING_MODELS_DIFFER.
- "Needs attention" = a live version that currently has any readiness issue. Such an assistant is not offered by `/available` as ready.
- Access policy is assistant-level, effective at once, audited, not versioned. Owners and admins get no automatic use of a restricted assistant (H-05).
- Per tenant limit `sp3.assistants.max-per-tenant` (default 50), 409 `ASSISTANT_LIMIT_REACHED`.

## Error codes
ASSISTANT_NOT_FOUND, ASSISTANT_VERSION_NOT_FOUND, ASSISTANT_NAME_CONFLICT, ASSISTANT_LIMIT_REACHED, ASSISTANT_VERSION_CONFLICT, ASSISTANT_NOT_READY, ASSISTANT_NO_DRAFT, ASSISTANT_NOT_PUBLISHED, ASSISTANT_ARCHIVED, ASSISTANT_ALREADY_ARCHIVED, ASSISTANT_NOT_ARCHIVED, ASSISTANT_VERSION_IS_DRAFT, ASSISTANT_HAS_NO_KNOWLEDGE_BASES, TENANT_NOT_ACTIVE, TENANT_CLOSED, plus the usual validation errors.

## Audit
Actions: ASSISTANT_CREATED, ASSISTANT_UPDATED, ASSISTANT_PUBLISHED, ASSISTANT_ARCHIVED, ASSISTANT_RESTORED, ASSISTANT_ACCESS_CHANGED, ASSISTANT_PLAYGROUND_USED. Details hold ids, counts and field names only. Instructions, questions, chunk text and vectors are never recorded.

## Playground
Runs `RetrievalService` with the chosen version's knowledge bases and retrieval limit, as the caller (the caller's document access applies, so a tester sees what they could read). `sufficient` also requires `bestScore >= minSimilarity` when one is set. The question is sent to the embedding provider (open item F-12).

## Changes to earlier epics (small, additive)
- `ApiException`: new overload `conflict(code, message, details)` (publish blockers).
- Departments: deleting a department is refused with `DEPARTMENT_IN_USE` also while an assistant access list names it; message text updated.

## Limitations
- "Needs attention" is computed for the page being listed, not as a filter across all assistants.
- No chat yet (EPIC-09); the playground only previews retrieval.
- Not yet run against live providers.

## Tests
`AssistantRulesTest`, `AssistantReadinessTest` (unit), `AssistantApiIT` (end to end: create, draft, publish, versions, archive, access, needs-attention, tenant isolation, playground).
