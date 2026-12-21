# EPIC-05 Phase 3: backend for documents and ingestion

Package `com.sp3.foundry.platform.document`. Decisions E-01..E-14 apply as approved (see `EPIC-05-analysis-and-plan.md`); the schema is described in `EPIC-05-decisions-and-database.md`.

## Flow

1. **Upload** (`POST /api/v1/knowledge-bases/{kb}/documents`, multipart part `file`): cheap checks (cleaned name, extension, tenant `ACTIVE`, knowledge base `ACTIVE`) → the file is streamed into storage with the size limit enforced while streaming → the type is decided from the **file signature** and must agree with the extension → optional virus scan → one transaction under a lock on the knowledge base: quota, file-name rule, duplicate-content rule, rows, job, audit. If anything fails after the file was stored, it is deleted again.
2. **Worker** (`IngestionWorker`, polls every 5 s): the database function `knowledge.claim_ingestion_job` leases one due job (`FOR UPDATE SKIP LOCKED`). The file is read and parsed **outside** any transaction; chunks and status are written in one short transaction and only while this worker still owns the lease.
3. **Result**: version `READY` with chunks (text, page number, section path), or `FAILED` with a safe error code.

## API

| Method and path | Permission | Notes |
|---|---|---|
| `GET /knowledge-bases/{kb}/documents` | `TENANT_DOC_READ` | `status` ACTIVE (default), ARCHIVED, ALL; `q`; `page`; `size` 1..100 |
| `POST /knowledge-bases/{kb}/documents` | `TENANT_DOC_MANAGE` | 201, `Location`, `ETag` |
| `GET /documents/{id}` | `TENANT_DOC_READ` | document, all versions, processing history (last 50 jobs); `ETag` |
| `POST /documents/{id}/versions` | `TENANT_DOC_MANAGE` | new current version; older versions are kept |
| `POST /documents/{id}/retry` | `TENANT_DOC_MANAGE` | only when the current version is `FAILED`; guarded by state, no `If-Match` |
| `POST /documents/{id}/archive`, `/restore` | `TENANT_DOC_MANAGE` | need `If-Match` (428, 400, 409 `DOCUMENT_VERSION_CONFLICT`) |

There is no tenant parameter, no download of originals (E-14) and no delete. Responses never contain storage keys or paths.

Error codes: `UNSUPPORTED_FILE_TYPE` (400), `MALWARE_DETECTED` (400), `FILE_TOO_LARGE` (413), `DOCUMENT_NOT_FOUND`/`KB_NOT_FOUND` (404; also for other tenants' ids), `DOCUMENT_NAME_CONFLICT`, `DOCUMENT_DUPLICATE`, `DOCUMENT_QUOTA_EXCEEDED`, `DOCUMENT_ARCHIVED`, `DOCUMENT_ALREADY_ARCHIVED`, `DOCUMENT_NOT_ARCHIVED`, `DOCUMENT_NOT_RETRYABLE`, `DOCUMENT_VERSION_CONFLICT`, `KB_ARCHIVED`, `TENANT_NOT_ACTIVE`, `TENANT_CLOSED` (409/403), `STORAGE_NOT_CONFIGURED`, `STORAGE_UNAVAILABLE` (503). Processing codes on a version: `NO_TEXT_EXTRACTED`, `EXTRACTION_FAILED`, `STORAGE_READ_FAILED`, `PROCESSING_ERROR`, `MAX_ATTEMPTS_EXCEEDED`, `LEASE_EXPIRED` (attempts only).

Audit (resource type `DOCUMENT`, no file names or content): `DOCUMENT_UPLOADED`, `DOCUMENT_VERSION_ADDED`, `DOCUMENT_RETRIED`, `DOCUMENT_ARCHIVED`, `DOCUMENT_RESTORED`, `INGESTION_COMPLETED`, `INGESTION_FAILED` (actor empty: system).

## Settings (all optional, prefix `sp3.documents.`)

`max-file-bytes` (25 MB), `max-documents-per-tenant` (1000), `max-bytes-per-tenant` (5 GB), `local-storage-dir`, `worker-enabled` (true), `worker-poll-millis` (5000), `lease-seconds` (300), `retry-backoff-seconds` (30, doubles per attempt), `chunk-size` (1000), `chunk-overlap` (150), `max-extracted-chars` (5,000,000), `max-pdf-pages` (2000). Out-of-range values stop the start-up.

Two things to know:

- **Local storage** needs `sp3.documents.local-storage-dir`. This patch adds `sp3.documents.local-storage-dir=local-documents` to `application-local.properties` (and `local-documents/` to `.gitignore`). The adapter refuses to start outside the `local` profile. Without the setting, uploads return 503 `STORAGE_NOT_CONFIGURED`.
- **Upload limit**: Spring Boot's default multipart limit is 1 MB. `DocumentConfig` defines the multipart configuration from `max-file-bytes`, so `spring.servlet.multipart.*` settings no longer apply.

## Rules worth knowing

- **Type**: PDF, DOCX, TXT, Markdown. A `.pdf` that is not a PDF, a `.txt` with binary content, a `.docx` that is not an Office package are refused. The browser's MIME type is ignored.
- **File name**: unique per knowledge base ignoring case (archived documents keep theirs); the message points to "upload a new version". The name of a document never changes; a version keeps its own original file name.
- **Duplicate content**: refused when the same SHA-256 is the *current* version of any document in the knowledge base. Re-uploading content that only exists as an old version is allowed.
- **Quota**: counts all documents and all stored version bytes of the tenant. It is checked under a lock on the knowledge base, so two parallel uploads into different knowledge bases of one tenant can exceed it by one file. EPIC-10 replaces it with real quotas.
- **Retries**: `STORAGE_READ_FAILED` and unexpected errors are retried (30 s, 60 s; 3 attempts); unreadable files fail at once.

## Libraries

Apache PDFBox 3.0.5 and Apache POI (`poi-ooxml`) 5.4.1, added to `pom.xml` (decision E-03). They were **not compiled or run in the authoring sandbox**; the first `mvn clean verify` is their first build.

## Tests

- `DocumentRulesTest` (unit): names, file-type detection, chunking, TXT/Markdown/PDF/DOCX extraction, local storage, settings.
- `DocumentApiIT` (integration, real PostgreSQL, in-memory storage): permissions, upload and processing of all four types, validation, size, quota, duplicates, versions, archive and restore, failure codes, retry, transient failures and the attempt limit, tenant isolation, tenant state, audit.
- Run with `mvn clean verify` and `SP3_TEST_PG_URL`, `SP3_TEST_PG_USER`, `SP3_TEST_PG_PASSWORD` set.

## Known limitations

- No OCR: scanned PDFs fail with `NO_TEXT_EXTRACTED`. DOCX pages are not numbered. Text, Markdown and DOCX are read as UTF-8 / Office XML only.
- Virus scanning is off by default; versions are marked `NOT_SCANNED`.
- A crashed worker's job is re-leased after `lease-seconds`; if it had used all attempts it is closed by the database without an `INGESTION_FAILED` audit entry.
- Documents of a suspended tenant keep being processed; new uploads are refused.
- Archiving a document does not cancel a job already queued.
- Only local-disk storage exists; a cloud adapter is a later task.
