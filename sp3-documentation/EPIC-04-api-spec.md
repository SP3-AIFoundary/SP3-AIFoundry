# EPIC-04 API specification: knowledge bases

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controller; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant parameter anywhere: the tenant is the one in the verified token. Tenant ids, query values and headers sent by a caller are ignored.
Changes need `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 `KB_VERSION_CONFLICT` if stale). Reads and changes return the version as `ETag`.

## Knowledge bases (`/knowledge-bases`)
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/knowledge-bases?status&q&page&size` | TENANT_KB_READ or MANAGE | `status` ACTIVE (default), ARCHIVED or ALL; `q` name contains, max 100; `size` 1..100 | 200 page, sorted by name ignoring case | 400 on bad parameters; 403 `TENANT_CLOSED` |
| GET `/knowledge-bases/{id}` | read | | 200 + ETag | 404 `KB_NOT_FOUND` (also for another tenant's id) |
| POST `/knowledge-bases` | TENANT_KB_MANAGE | `{name, [description]}` | 201 + Location + ETag | 400 `VALIDATION_FAILED`; 409 `KB_NAME_CONFLICT`, `TENANT_NOT_ACTIVE` |
| PATCH `/knowledge-bases/{id}` | MANAGE | `{[name], [description]}`; omitted = unchanged, `""` clears the description | 200 + ETag | 404; 409 `KB_ARCHIVED`, `KB_NAME_CONFLICT`, `KB_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| POST `/knowledge-bases/{id}/archive` | MANAGE | | 200 | 404; 409 `KB_ALREADY_ARCHIVED`, `KB_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| POST `/knowledge-bases/{id}/restore` | MANAGE | | 200 | 404; 409 `KB_NOT_ARCHIVED`, `KB_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |

There is no DELETE endpoint (C-04). The database also gives the application role no DELETE right.

Fields: `knowledgeBaseId, name, description, status (ACTIVE or ARCHIVED), createdAt, updatedAt, archivedAt, version`. Page: `{items, page, size, totalElements, totalPages}`.

Rules: name 1..200 characters after trimming and Unicode NFC normalisation, no control characters; description up to 2000 characters (line breaks allowed); names unique per tenant ignoring case across active and archived bases; archived bases cannot be edited; changes only while the tenant is ACTIVE; a request that changes nothing returns the base unchanged without a new version.

Audit actions (resource type `KNOWLEDGE_BASE`): `KB_CREATED`, `KB_UPDATED` (details: the names of changed fields), `KB_ARCHIVED`, `KB_RESTORED`. Names and descriptions are never audited.

Permissions: TENANT_KB_READ for owner, admin, member, reviewer; TENANT_KB_MANAGE for owner and admin; platform administrators have neither.
