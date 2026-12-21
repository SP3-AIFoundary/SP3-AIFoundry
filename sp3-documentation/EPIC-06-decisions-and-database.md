# EPIC-06 Phase 2: decisions and database

Decisions F-01..F-12 were taken with my recommended defaults ("take your defaults", 2026-12-20). Your PostgreSQL offers pgvector 1.0.0 (not yet installed in `SP3AIFoundry`).

## Before you run `mvn clean verify` or start the service
Run once, as a superuser, in the **application database** (`SP3AIFoundry`):

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

Migration V20 contains `CREATE EXTENSION IF NOT EXISTS vector`, which does nothing when the extension exists. If `sp3_migrator` is not allowed to create extensions, V20 fails without the step above. The integration tests create a fresh database each run as the user in `SP3_TEST_PG_USER`; that user needs the same right (a superuser has it).

## Migrations
| File | Content |
|---|---|
| `V20__embeddings_and_indexing.sql` | pgvector extension; `INDEXED` status; indexing state columns on `document_versions`; `knowledge_bases.embedding_config_id`; table `chunk_embeddings`; trigger rules for the model of a knowledge base; function `claim_indexing_version` |
| `V21__embedding_grants_and_row_level_security.sql` | grants (SELECT, INSERT, DELETE only), tenant row-level security, EXECUTE on the claim function for the app role only |

## Design as built
- **Vector size 1024 (F-02).** `chunk_embeddings.embedding` is `vector(1024)`. A knowledge base can only use an EMBEDDING model of its own tenant whose catalogue entry has 1024 dimensions (trigger). Another size needs a new migration and a re-index.
- **Model per knowledge base (F-05).** `embedding_config_id` points at the tenant's model configuration. It cannot be changed or removed while vectors exist; re-indexing deletes the vectors first.
- **Vectors.** One row per chunk with model code, embedding version (`v1`), token count. Composite keys tie it to the chunk's tenant, document and version. Deleted with its chunk (so a retry of ingestion drops stale vectors). No UPDATE right. No vector index: exact search first (F-06).
- **Indexing state (small change to F-07).** The plan said indexing would run inside the ingestion job. A model can be chosen after documents are already READY (F-08), so indexing is instead driven by **state**: a READY current version of an active document in an active knowledge base with an enabled model, in an active tenant, is due. `claim_indexing_version(worker, lease, max_attempts)` leases it (`FOR UPDATE SKIP LOCKED`), with the same lease and attempt pattern as ingestion; a version out of attempts is closed `FAILED` / `MAX_ATTEMPTS_EXCEEDED`. The worker is a second scheduled loop, not a second queue table.
- **No new permission.** Choosing the model and re-indexing use `TENANT_KB_MANAGE`; reading uses the existing permissions.

## What was and was not verified
- 90 SQL checks (new) and the 93 EPIC-05 checks passed on PostgreSQL 16 in my sandbox. **pgvector is not installed there**, so the sandbox run replaced `vector(1024)` by `real[]` and skipped the extension line. Not verified by me: the extension statement itself, the 1024-size check, the `<=>` operator, the `array::vector` casts. These first run in `EmbeddingSchemaMigrationIT` on your machine.
- `EmbeddingSchemaMigrationIT` (new, 6 tests) was syntax-scanned only.
