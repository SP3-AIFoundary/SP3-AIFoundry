# EPIC-07 API specification: departments, document access, retrieval

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controllers; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant parameter: the tenant is the one in the verified token. Tenant ids, user ids, query values and headers sent by a caller are ignored.
Changes use `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 with the resource's own code if stale). Reads return the version as `ETag`.

## Endpoints
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/departments?q&page&size` | TENANT_USER_READ | | 200 page of `Department` | |
| POST `/departments` | TENANT_USER_MANAGE | `{name, description?}` | 201 + ETag: `DepartmentDetail` | 400 `VALIDATION_FAILED`; 409 `DEPARTMENT_NAME_CONFLICT`, `TENANT_NOT_ACTIVE` |
| GET `/departments/{id}` | TENANT_USER_READ | | 200 + ETag: `DepartmentDetail` | 404 `DEPARTMENT_NOT_FOUND` (also another tenant's id) |
| PUT `/departments/{id}` | TENANT_USER_MANAGE | `{name, description?}`, If-Match | 200 + ETag | 400; 404; 409 `DEPARTMENT_NAME_CONFLICT`, `DEPARTMENT_VERSION_CONFLICT` |
| PUT `/departments/{id}/members` | TENANT_USER_MANAGE | `{userIds[]}` (replaces the list; up to 1000, no duplicates, tenant members only), If-Match | 200 + ETag | 400 `VALIDATION_FAILED`; 404; 409 `DEPARTMENT_VERSION_CONFLICT` |
| DELETE `/departments/{id}` | TENANT_USER_MANAGE | If-Match | 204 | 404; 409 `DEPARTMENT_IN_USE` (it protects a document), `DEPARTMENT_VERSION_CONFLICT` |
| GET `/documents/{id}/access` | TENANT_DOC_MANAGE | | 200 + ETag (document version): `DocumentAccess` | 404 `DOCUMENT_NOT_FOUND` |
| PUT `/documents/{id}/access` | TENANT_DOC_MANAGE | `{mode: TENANT or RESTRICTED, principals[{type: USER or DEPARTMENT, id}]}`, If-Match | 200 + new ETag | 400 `VALIDATION_FAILED` (field `principals`: TENANT with entries, RESTRICTED without, more than 100, duplicates, unknown or deactivated user, unknown department); 404; 409 `DOCUMENT_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE`; 403 closed tenant |
| POST `/retrieval/search` | TENANT_KB_MANAGE | `{knowledgeBaseIds[1..10], query (1..2000 chars), limit? (1..20, default 8)}` | 200: `SearchResult` | 400; 404 `KB_NOT_FOUND`; 409 `KB_ARCHIVED`, `EMBEDDING_MODEL_REQUIRED`, `EMBEDDING_MODELS_DIFFER`, `EMBEDDING_NOT_CONFIGURED`, `EMBEDDING_DIMENSION_MISMATCH`; 503 `EMBEDDING_UNAVAILABLE` |
| GET `/knowledge-bases/{id}/documents`, GET `/documents/{id}` (existing) | unchanged | | now carry `accessMode` | unreadable documents are 404 for people without `TENANT_DOC_MANAGE` |

## Fields
- **Department:** `departmentId, name, description, memberCount, createdAt, updatedAt, version`. **DepartmentDetail:** `department`, `members[{userId, email, displayName, status}]`.
- **DocumentAccess:** `documentId, mode, principals[{type, id, name, email}], version`. **DocumentResponse** gained `accessMode`.
- **SearchResult:** `results[{rank, score, text, source{documentId, fileName, versionNumber, pageNumber, sectionPath, chunkId, knowledgeBaseId}}]`, `bestScore`, `sufficient`.

## Rules
- A document is readable by a user when it is `TENANT` and the user is an active member, or `RESTRICTED` and the user is listed or belongs to a listed department. A restricted document with no rows is readable by nobody. One database function, `knowledge.readable_documents`, defines this for lists, detail and retrieval.
- Owners and admins have no automatic access to restricted documents in retrieval. They see all documents in the management list and can change the list.
- Retrieval is always for the caller. Unreadable documents are never returned, counted or named. Provider failures never lead to an unfiltered search (fail closed).
- `sufficient` is false when nothing readable was found, or when the best score is below `sp3.retrieval.min-similarity` (off by default).
- No endpoint returns vectors, storage keys, provider keys or other users' data.

## Audit
`DEPARTMENT_CREATED/UPDATED/DELETED/MEMBERS_CHANGED` (resource type DEPARTMENT, counts only); `DOCUMENT_ACCESS_CHANGED` (previous mode, mode, counts of users and departments); `RETRIEVAL_PERFORMED` (counts of knowledge bases and results, `sufficient`). Questions, passage text, names, e-mail addresses, vectors and credentials are never audited.

## Permissions
No new permission. Owner and admin hold TENANT_USER_READ/MANAGE, TENANT_DOC_MANAGE and TENANT_KB_MANAGE; member and reviewer hold neither management permission. Platform administrators have no access to departments or access lists (tenant-only row-level security).
