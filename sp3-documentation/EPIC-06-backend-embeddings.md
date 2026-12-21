# EPIC-06 Phase 3: backend for embeddings and indexing

Decisions F-01..F-12 as taken (defaults). Schema: `EPIC-06-decisions-and-database.md`. **Before anything runs, pgvector must exist in the database** (`CREATE EXTENSION IF NOT EXISTS vector;` as a superuser in `SP3AIFoundry`).

## Flow
1. A document reaches `READY` (EPIC-05) and its knowledge base has an embedding model.
2. `IndexingWorker` (polls every 5 s) calls `DocumentIndexer.runOnce()`. The database function `knowledge.claim_indexing_version` leases one due version (`FOR UPDATE SKIP LOCKED`).
3. The indexer reads the chunks, calls the embedding model through the gateway in batches (default 32), extends the lease after every batch, then stores all vectors and sets `INDEXED` in one short transaction. **No transaction is open while the provider is called.**
4. The result is written only while the worker still owns the lease, the version is still `READY` and the knowledge base still uses the claimed model (row lock on the knowledge base, so a re-index cannot interleave).

A version is due when: it is `READY`, it is the current version of an ACTIVE document, the knowledge base is ACTIVE with an enabled model, the tenant is ACTIVE, and no retry delay is pending. If no model is chosen the document simply stays `READY`.

## Gateway
`ModelGateway.embed(target, EmbeddingRequest)` returns one vector per text in request order plus the input tokens. Same secret handling, retries, breaker and error codes as chat. `ProviderAdapter.embed` defaults to `NO_ADAPTER`.
| Provider | Embeddings |
|---|---|
| NVIDIA | `POST /v1/embeddings`; `input_type` passage (documents) or query; `truncate: END`. **Wire format tested against a local fake server only; not yet verified live.** |
| OpenAI | same endpoint, no extra fields. Not verified live. |
| Gemini, Anthropic | not implemented (`NO_ADAPTER`) |

## Failure handling
| Situation | Result |
|---|---|
| Timeout, provider unavailable, rate limit, open breaker, unexpected error | stays `READY`; retried after 30 s, 60 s...; the database closes it as `FAILED` / `MAX_ATTEMPTS_EXCEEDED` after 3 attempts |
| Model, provider, key or adapter unusable (auth failed, secret missing, no adapter, model disabled) | `FAILED` / `EMBEDDING_NOT_CONFIGURED` |
| Provider refuses the request | `FAILED` / `EMBEDDING_FAILED` |
| Wrong vector size or count | `FAILED` / `EMBEDDING_DIMENSION_MISMATCH` or `EMBEDDING_FAILED` |
A failed document is retried with the existing `POST /documents/{id}/retry` (it is processed again from the file, then indexed). Audit: `INDEXING_COMPLETED` (chunks, model code, input tokens, attempt) and `INDEXING_FAILED` (code). No text or vectors in logs or audit.

## API (knowledge base, tenant from the token)
| Method and path | Permission | Notes |
|---|---|---|
| `GET /knowledge-bases/{id}/embedding` | TENANT_KB_READ or MANAGE | model (or none), `modelChosen`, `modelUnavailable`, counts of current versions: indexed, waiting, processing, failed; ETag = knowledge base version |
| `PUT /knowledge-bases/{id}/embedding-model` | TENANT_KB_MANAGE | `{modelId}` from `GET /api/v1/models?purpose=EMBEDDING`; If-Match; 400 when the model is not enabled for embeddings in the tenant or is not 1024-dimensional; 409 `EMBEDDING_MODEL_LOCKED` when vectors from another model exist; 409 `KB_ARCHIVED` |
| `POST /knowledge-bases/{id}/reindex` | TENANT_KB_MANAGE | optional `{modelId}`; deletes the base's vectors, sets its `INDEXED` versions back to `READY`, optionally changes the model; If-Match; 409 `EMBEDDING_MODEL_REQUIRED` |
Audit: `KB_EMBEDDING_MODEL_SET`, `KB_REINDEX_REQUESTED` (counts only).

## Internal similarity search
`ChunkSearchRepository.nearest(tenant, knowledgeBaseIds, queryVector, limit)`: exact cosine search, **no endpoint yet** (EPIC-07). The filters are inside the query: the tenant, the listed ACTIVE knowledge bases, ACTIVE documents, and only each document's current version. Document-level user permissions come with EPIC-07.

## Settings (all optional, prefix `sp3.indexing.`)
`enabled` (true), `poll-millis` (5000), `batch-size` (32), `max-attempts` (3), `lease-seconds` (300), `backoff-seconds` (30). No existing setting changes.

## Tests
- `EmbeddingAdaptersTest`, `GatewayEmbeddingTest`, `IndexingRulesTest` (unit; wire format over local HTTP, retries, settings).
- `EmbeddingIndexingIT` (integration, real PostgreSQL with pgvector, fake provider): indexing and batching, model rules and lock, re-index, failures and retry, documents that are not due, similarity search filters.
- Run with `mvn clean verify`; `SP3_TEST_PG_*` set and the test user allowed to create the extension.

## Known limitations
- Only 1024-dimensional models. Only NVIDIA and OpenAI adapters; neither verified live.
- Token counts are logged and audited per document, not stored per chunk or billed (EPIC-10).
- Chunk text is sent to the embedding provider (data-processing terms are the customer's decision).
- No vector index (exact search). Add HNSW after measuring.
- A disabled model leaves documents `READY` (the status endpoint shows `modelUnavailable`); a changed provider key problem fails documents with `EMBEDDING_NOT_CONFIGURED`, which need a manual retry.
- Queries are embedded by the future retrieval code (EPIC-07), not here.
