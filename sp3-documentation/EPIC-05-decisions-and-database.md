# EPIC-05 Phase 2: decisions and database

Decisions E-01 to E-14 were approved as recommended (see `EPIC-05-analysis-and-plan.md`). This document records how the database applies them.

## Migrations

| File | Content |
|---|---|
| `V17__documents_and_ingestion.sql` | Tables `documents`, `document_versions`, `kb_documents`, `ingestion_jobs`, `ingestion_attempts`, `document_chunks`; triggers; function `knowledge.claim_ingestion_job` |
| `V18__document_permissions.sql` | `TENANT_DOC_READ` (owner, admin, member, reviewer), `TENANT_DOC_MANAGE` (owner, admin) |
| `V19__document_grants_and_row_level_security.sql` | Runtime-role grants and tenant-only row-level security |

## Tables

- **documents**: tenant, file name (no path separators or control characters, 1 to 255), `ACTIVE`/`ARCHIVED`, current version, audit columns, `version` for ETag. File name and creation details never change.
- **document_versions**: one stored file per row: original name, MIME type (PDF, DOCX, plain text, Markdown only), size (hard cap 100 MB; the configured limit, 25 MB by default, is enforced by the application), SHA-256, random object key that must start with `tenants/<tenant id>/`, scan status (`NOT_SCANNED`, `CLEAN`, `INFECTED`), processing status (`UPLOADED`, `QUEUED`, `PROCESSING`, `READY`, `FAILED`), safe error code, page and chunk counts. Everything except the processing outcome is immutable. An `INFECTED` version must be `FAILED`.
- **kb_documents**: link of a document to a knowledge base. `name_key` (lower-cased file name, set by a trigger) makes file names unique per knowledge base, ignoring case. Only one link is created now (E-13).
- **ingestion_jobs**: the queue (E-04): status, attempt count and limit (default 3), next attempt time, lease owner and expiry, error code. At most one open (`QUEUED` or `RUNNING`) job per version, so a double retry cannot queue twice. A retry is a new job.
- **ingestion_attempts**: every try with outcome and error code. Never holds file content.
- **document_chunks**: text chunks with page number, section path and a JSON metadata object, 1 to 20,000 characters each. Derived data, rebuilt on retry; this is the only table where the runtime role may delete.

Archive state (`documents.status`) is separate from processing state (`document_versions.processing_status`); EPIC-06 will add `INDEXED` to the latter (a new migration).

## Rules enforced by the database

- Every table has `tenant_id`; child rows reference their parents together with the tenant, so a row can never point at another tenant's data.
- New documents, versions and links are accepted only while the tenant is `ACTIVE`. Processing results (version status, jobs, attempts, chunks) are not blocked, so a worker can finish work for a tenant suspended meanwhile.
- A version can only be added to an `ACTIVE` document; a link only into an `ACTIVE` knowledge base. An archived document keeps its current version.
- The runtime role has no DELETE except on `document_chunks`. Row-level security uses the same tenant-only condition as knowledge bases; platform administrators see nothing.

## Job claiming

Row-level security hides all jobs from a session without tenant context, which is right for the API but would blind the worker. `knowledge.claim_ingestion_job(worker, lease_seconds)` is `SECURITY DEFINER`, executable only by the runtime role, and does exactly one thing: it leases the oldest due job (`FOR UPDATE SKIP LOCKED`), including jobs whose lease expired, records the attempt and marks the version `PROCESSING`. It returns identifiers only. A job that has used all attempts is closed as `FAILED` (`MAX_ATTEMPTS_EXCEEDED`) instead of being handed out again. The worker then sets the tenant context and works under normal row-level security.

## Verification

- Migrations V1 to V19 were applied to a temporary PostgreSQL 16 and 93 SQL checks passed (constraints, triggers, claim function, permission seed, row-level security as the runtime role).
- `DocumentSchemaMigrationIT` repeats these checks through JDBC. **It has not been run here**: run `mvn clean verify` with `SP3_TEST_PG_URL`, `SP3_TEST_PG_USER` and `SP3_TEST_PG_PASSWORD` set.
- `IdentitySchemaMigrationIT` and `UserManagementApiIT.rolesCatalogue` were updated for the two new permissions (16 permissions; owner and admin 8; member and reviewer 2).

## Open points

- Object key layout `tenants/<tenant id>/<random>` is final for the local adapter; a cloud-storage adapter can keep it.
- The 100 MB database cap is a safety net above the configurable application limit.
