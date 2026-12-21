# EPIC-05 API specification: documents and ingestion

Base path `/api/v1`. JSON, except upload (multipart). Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controller; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant parameter anywhere: the tenant is the one in the verified token. Tenant ids, query values and headers sent by a caller are ignored.
`archive` and `restore` need `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 `DOCUMENT_VERSION_CONFLICT` if stale). Reads and changes return the document version as `ETag`.

## Documents
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/knowledge-bases/{kb}/documents?status&q&page&size` | TENANT_DOC_READ or MANAGE | `status` ACTIVE (default), ARCHIVED or ALL; `q` file name contains; `size` 1..100 | 200 page | 400 on bad parameters; 404 `KB_NOT_FOUND`; 403 `TENANT_CLOSED` |
| POST `/knowledge-bases/{kb}/documents` | TENANT_DOC_MANAGE | multipart, one part named `file` | 201 + Location + ETag, processing starts in the background | 400 `UNSUPPORTED_FILE_TYPE`, `MALWARE_DETECTED`, `VALIDATION_FAILED`; 413 `FILE_TOO_LARGE`; 404 `KB_NOT_FOUND`; 409 `KB_ARCHIVED`, `DOCUMENT_NAME_CONFLICT`, `DOCUMENT_DUPLICATE`, `DOCUMENT_QUOTA_EXCEEDED`, `TENANT_NOT_ACTIVE`; 503 `STORAGE_NOT_CONFIGURED`, `STORAGE_UNAVAILABLE` |
| GET `/documents/{id}` | read | | 200 + ETag: document, all versions, last 50 processing jobs | 404 `DOCUMENT_NOT_FOUND` (also for another tenant's id) |
| POST `/documents/{id}/versions` | MANAGE | multipart, part `file` | 200 + ETag, new current version | as upload, plus 404, 409 `DOCUMENT_ARCHIVED` |
| POST `/documents/{id}/retry` | MANAGE | none; guarded by state, no If-Match | 200 | 404; 409 `DOCUMENT_NOT_RETRYABLE` (current version is not FAILED), `TENANT_NOT_ACTIVE` |
| POST `/documents/{id}/archive` | MANAGE | If-Match | 200 | 404; 409 `DOCUMENT_ALREADY_ARCHIVED`, `DOCUMENT_VERSION_CONFLICT`, `TENANT_NOT_ACTIVE` |
| POST `/documents/{id}/restore` | MANAGE | If-Match | 200 | 404; 409 `DOCUMENT_NOT_ARCHIVED`, `DOCUMENT_VERSION_CONFLICT`, `KB_ARCHIVED`, `TENANT_NOT_ACTIVE` |

There is no DELETE endpoint and no download of originals (E-14). The database gives the application role no DELETE right except on chunks. Responses never contain storage keys or paths.

## Fields
- **Document:** `documentId, knowledgeBaseId, fileName, status (ACTIVE or ARCHIVED), currentVersion, createdAt, updatedAt, archivedAt, version`.
- **Version:** `versionId, versionNumber, originalFileName, mimeType, sizeBytes, checksumSha256, scanStatus (NOT_SCANNED, CLEAN, INFECTED), processingStatus (UPLOADED, QUEUED, PROCESSING, READY, FAILED), errorCode, pageCount, chunkCount, createdAt`.
- **Job:** `jobId, versionNumber, status, attemptCount, maxAttempts, errorCode, createdAt, finishedAt`.
- **Detail:** `{document, versions[], ingestionHistory[]}`. Page: `{items, page, size, totalElements, totalPages}`.
- Chunks are stored (text, page, section path) but **not exposed** by any endpoint in this epic.

## Rules
- Types: PDF, DOCX, TXT, Markdown. Decided from the file signature, which must agree with the extension; the browser MIME type is ignored.
- Size: `sp3.documents.max-file-bytes` (default 25 MB), enforced while streaming.
- File name unique per knowledge base ignoring case, archived documents included. Same content (SHA-256) as the *current* version of another document in the knowledge base is refused.
- Quota: documents and stored bytes per tenant (defaults 1000 and 5 GB; real quotas come with EPIC-10).
- Uploads and changes only while the tenant is ACTIVE and the knowledge base is ACTIVE.
- Processing codes on a version: `NO_TEXT_EXTRACTED`, `EXTRACTION_FAILED` (permanent); `STORAGE_READ_FAILED`, `PROCESSING_ERROR` (retried, 30 s doubling, 3 attempts, then `MAX_ATTEMPTS_EXCEEDED`); `LEASE_EXPIRED` (attempts only).

## Audit
Resource type `DOCUMENT`: `DOCUMENT_UPLOADED`, `DOCUMENT_VERSION_ADDED`, `DOCUMENT_RETRIED`, `DOCUMENT_ARCHIVED`, `DOCUMENT_RESTORED`, `INGESTION_COMPLETED`, `INGESTION_FAILED` (actor empty: system). File names and content are never audited.

## Permissions
TENANT_DOC_READ for owner, admin, member, reviewer; TENANT_DOC_MANAGE for owner and admin; platform administrators have neither. Totals now: 16 permissions; owner and admin hold 8; member and reviewer hold 2.
