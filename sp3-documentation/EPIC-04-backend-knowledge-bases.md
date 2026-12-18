# EPIC-04 Phase 3: knowledge-base backend

Status: written and syntax-checked, **not yet compiled or run** (no Maven in the authoring environment). Evidence comes from your `mvn clean verify`.

Implements FR-KB-001 and FR-KB-002 with decisions C-01 to C-12 (see `EPIC-04-decisions-and-database.md`). Package: `com.sp3.foundry.platform.knowledge`.

## Endpoints (`/api/v1/knowledge-bases`)

The tenant is always the one in the verified token. There is no tenant parameter; tenant ids, query values and headers sent by the caller are ignored.

| Method and path | Permission | Result |
|---|---|---|
| `GET /` | `TENANT_KB_READ` or `TENANT_KB_MANAGE` | page of bases; `status` = ACTIVE (default), ARCHIVED or ALL; `q` = name contains; `page`, `size` 1..100; sorted by name ignoring case |
| `GET /{id}` | read | the base, with `ETag` |
| `POST /` | `TENANT_KB_MANAGE` | 201, `Location`, `ETag` |
| `PATCH /{id}` | manage | changed base. `name` and `description` optional; an empty description clears it |
| `POST /{id}/archive` | manage | status ARCHIVED |
| `POST /{id}/restore` | manage | status ACTIVE |

There is no delete. Every change needs `If-Match: "<version>"`. Response fields: `knowledgeBaseId, name, description, status, createdAt, updatedAt, archivedAt, version`.

## Rules and error codes

| Situation | Response |
|---|---|
| name empty, over 200 characters, or contains control characters; description over 2000 | 400 `VALIDATION_FAILED` with the field |
| name already used in the tenant (case-insensitive, after trimming and Unicode NFC, archived bases included) | 409 `KB_NAME_CONFLICT` |
| `If-Match` missing / malformed / stale | 428 `IF_MATCH_REQUIRED` / 400 `INVALID_IF_MATCH` / 409 `KB_VERSION_CONFLICT` |
| edit of an archived base | 409 `KB_ARCHIVED` |
| archive an archived base / restore an active one | 409 `KB_ALREADY_ARCHIVED` / 409 `KB_NOT_ARCHIVED` |
| unknown id, or an id of another tenant (identical answer) | 404 `KB_NOT_FOUND` |
| change while the tenant is not ACTIVE | 409 `TENANT_NOT_ACTIVE` |
| read while the tenant is CLOSED | 403 `TENANT_CLOSED` |
| missing permission | 403 `FORBIDDEN` |

A request that changes nothing returns the base unchanged: no new version and no audit entry.

## Security

- Permissions come from the database on every request, so losing a role takes effect immediately with the same token.
- Row-level security (V16) and an explicit tenant condition in every statement both enforce isolation. Rows are locked (`FOR UPDATE`) before the version check.
- Platform administrators hold no knowledge permission (C-03).
- Audit: `KB_CREATED`, `KB_UPDATED` (lists the changed field names), `KB_ARCHIVED`, `KB_RESTORED`, resource type `KNOWLEDGE_BASE`. Names and descriptions are never written to the audit log or to application logs.

## Notes

- The sign-in layer already refuses tokens of tenants that are no longer ACTIVE, so in practice the service-level tenant checks are a second line of defence; the database trigger of V14 is a third.
- `KnowledgeIfMatch` repeats the small `IfMatchHeader` of the model registry, so EPIC-03 code was not touched. Moving both to a shared place is a possible later clean-up.

## Tests

- `KnowledgeRulesTest` (unit): name and description cleaning, list filters, search escaping, If-Match parsing.
- `KnowledgeApiIT` (integration, real PostgreSQL and tokens, 10 tests): permission matrix for all five roles and anonymous, create and read, name rules, update and versions, archive and restore, filters and paging, tenant isolation (guessed ids, request values), role loss, inactive tenant, audit.

Run with the `SP3_TEST_PG_*` variables set, as for the other integration tests.
