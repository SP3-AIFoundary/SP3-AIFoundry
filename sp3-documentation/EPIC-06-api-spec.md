# EPIC-06 API specification: embeddings and indexing

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controller; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant parameter: the tenant is the one in the verified token. Tenant ids, query values and headers sent by a caller are ignored.
`PUT embedding-model` and `POST reindex` need `If-Match: "<knowledge base version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 `KB_VERSION_CONFLICT` if stale). The status endpoint returns the knowledge base version as `ETag`.

## Endpoints
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/knowledge-bases/{id}/embedding` | TENANT_KB_READ or MANAGE | | 200 + ETag: `EmbeddingStatusResponse` | 404 `KB_NOT_FOUND` (also another tenant's id); 403 `TENANT_CLOSED` |
| PUT `/knowledge-bases/{id}/embedding-model` | TENANT_KB_MANAGE | `{modelId}`, If-Match | 200 + new ETag: `EmbeddingStatusResponse` | 400 `VALIDATION_FAILED` (`modelId` missing, model not enabled for embeddings in this tenant, not active, no key, or not 1024 dimensions); 404; 409 `EMBEDDING_MODEL_LOCKED` (vectors from another model exist), `KB_ARCHIVED`, `KB_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| POST `/knowledge-bases/{id}/reindex` | TENANT_KB_MANAGE | optional `{modelId}`, If-Match | 200 + new ETag: `EmbeddingStatusResponse` | 400 as above for a new model; 404; 409 `EMBEDDING_MODEL_REQUIRED` (none chosen and none given), `KB_ARCHIVED`, `KB_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| GET `/models?purpose=EMBEDDING` (existing, EPIC-03) | TENANT_MODEL_READ | | 200: models the tenant may use for embeddings, with `embeddingDimensions` | |

## Fields
- **EmbeddingStatusResponse:** `embeddingModel` (`{modelId, displayName, providerCode, dimensions}` or null), `modelChosen`, `modelUnavailable` (a model is chosen but cannot be used now), `documentsIndexed`, `documentsWaiting`, `documentsProcessing`, `documentsFailed` (counts of current versions of ACTIVE documents), `version`.
- Document versions now also report `processingStatus` `INDEXED` (existing document endpoints, EPIC-05).

## Rules
- Only models whose catalogue entry has 1024 dimensions are accepted.
- The model of a knowledge base cannot be changed or removed while its vectors exist; re-index removes them first. A re-index with a new model changes the model in the same step.
- Re-index sets the knowledge base's `INDEXED` versions back to `READY`; the worker then indexes them again. Vectors of documents that are `READY`, `FAILED` or archived are not affected beyond that.
- A document without a chosen model stays `READY`. It is indexed once a model is set.
- Indexing failures appear as version codes: `EMBEDDING_NOT_CONFIGURED`, `EMBEDDING_FAILED`, `EMBEDDING_DIMENSION_MISMATCH`, or `MAX_ATTEMPTS_EXCEEDED` after 3 attempts with backoff. Retry with the existing `POST /documents/{id}/retry`.
- No endpoint returns vectors, chunk text or provider keys. The internal similarity query has no HTTP endpoint.

## Audit
Resource type `KNOWLEDGE_BASE`: `KB_EMBEDDING_MODEL_SET`, `KB_REINDEX_REQUESTED` (counts only). Resource type `DOCUMENT`: `INDEXING_COMPLETED` (chunks, model code, input tokens, attempt), `INDEXING_FAILED` (code); actor empty: system. Text, vectors and credentials are never audited.

## Permissions
No new permission. Owner and admin hold TENANT_KB_MANAGE; member and reviewer can read the status. Platform administrators have none of these.
