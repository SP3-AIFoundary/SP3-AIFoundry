# EPIC-06 Embedding and vector indexing: Phase 1 analysis and plan

Status: analysis only. Nothing is built. You said "take your defaults", so section 5 lists what I will build unless you object. Items marked **needs you** cannot be decided by me.

Sources: consolidated documentation (FR-RAG-001..008, section "Vector search considerations", AI_RAG_DESIGN "Embeddings", delivery plan "Knowledge", EPIC-06 in the epic list, and the note "select the embedding model and dimension before creating the vector table").

## 1. Requirements
| # | Requirement | Source |
|---|---|---|
| R-01 | Generate embeddings with a configured embedding model | FR-RAG-002 |
| R-02 | Store the model code and embedding version with every vector | DATABASE: `chunk_embeddings(chunk_id, embedding_model_code, embedding_version, embedding)` |
| R-03 | Never mix incompatible dimensions in one vector column or index | DATABASE s5 |
| R-04 | Exact search first; add HNSW or IVFFlat only after measuring | DATABASE s5 |
| R-05 | Tenant (and later ACL) filters are part of the query, not applied afterwards | DATABASE s5, FR-RAG-004 |
| R-06 | Re-embed when the model or dimension changes | AI_RAG_DESIGN s4 |
| R-07 | Embedding cost tracked separately from generation cost | AI_RAG_DESIGN s4 (storing usage is EPIC-10; we must at least capture token counts) |
| R-08 | A document reaches status `INDEXED` | EPIC-05 plan |
| R-09 | Provider credentials only server-side, never in logs | standing rule |

Retrieval for users, the permission-aware filter and the RAG endpoint are EPIC-07 and later. EPIC-06 builds the index and a **platform-internal** similarity query that EPIC-07 will use; it is not exposed to browsers.

## 2. What exists and what is missing
| Exists | Missing |
|---|---|
| `document_chunks` with text, page and section, rebuilt on retry (V17) | `chunk_embeddings` table, vector column, pgvector extension |
| Model catalogue with `supports_embedding` and an immutable `embedding_dimensions`; tenant allow-list by purpose `EMBEDDING` (V11) | A way to say which embedding model a knowledge base or tenant uses |
| Gateway (`ModelGateway.chat`), adapters for OpenAI, Anthropic, Gemini, NVIDIA; NVIDIA verified live | **No embedding call** in the gateway or any adapter |
| Ingestion worker and job queue (EPIC-05) ending at `READY` | Indexing step and `INDEXED` status |
| Version status `UPLOADED, QUEUED, PROCESSING, READY, FAILED` | `INDEXED` and an indexing failure code |

## 3. Risks that need your attention first
1. **pgvector must be installed in your PostgreSQL.** The platform currently creates only `pg_trgm`. A standard Windows PostgreSQL install does not include pgvector. `CREATE EXTENSION vector` also needs the migrator role to be allowed to create it. **Needs you:** tell me whether pgvector is installed locally (`SELECT * FROM pg_available_extensions WHERE name = 'vector';`). If not, it has to be installed first (a prebuilt Windows binary or building from source), otherwise `mvn clean verify` and the app will not start after the new migration.
2. **I cannot run pgvector in my sandbox** (not installed, no network). My checks of the vector migration and queries will be limited to syntax and logic that I can test without the type. The first real run will be yours. I will say so in the completion report and keep every vector-specific statement in one small repository class so a failure is easy to fix.
3. **The dimension is fixed per column.** Embedding models differ (for example 768, 1024, 1536, 3072). The consolidated documents say to choose it deliberately.
4. **Embedding calls cost money and can be rate limited.** The ingestion queue must retry transient errors and not hammer a provider.
5. **No embedding adapter has been verified live.** Only NVIDIA chat has been. I will build embeddings for NVIDIA first, because it is the one provider you can test, and add OpenAI and Gemini embeddings if you want them.

## 4. Proposed design (nothing built)
**Dimension strategy (R-03).** One table per dimension is heavy. Default: a single table `knowledge.chunk_embeddings` with a `vector(1024)` column, and a catalogue rule that only embedding models with `embedding_dimensions = 1024` can be selected for knowledge bases for now. Another dimension means a new migration with its own column or table and a re-embed (documented, not automated). This keeps indexes valid and queries simple. 1024 matches NVIDIA's `nv-embedqa-e5-v5`, so you can test live.

**Which model (R-01).** The knowledge base gets an `embedding_model_config_id` fixed at the time its first document is indexed (a link to the tenant's enabled EMBEDDING model). Changing it afterwards is refused while vectors exist; a controlled "re-index" action does the change (R-06). Until a model is chosen, new documents stop at `READY` and the screen says "choose an embedding model to index".

**Schema.** `chunk_embeddings(chunk_id PK/FK, tenant_id, document_id, version_id, kb_embedding model reference, embedding_model_code, embedding_version, embedding vector(1024), token_count, created_at)` with the same composite tenant keys, RLS (tenant only), no DELETE for the app role except cascade-by-rebuild, and an exact-search query path first (R-04). No ANN index in this epic. A migration note records the measurement needed before adding HNSW. Version status gains `INDEXED`; an `INDEX_FAILED`-type error code uses the existing `FAILED` plus `error_code`.

**Gateway.** Add `EmbeddingRequest` / `EmbeddingResult` (vectors, token usage) and `ModelGateway.embed`, with `ProviderAdapter.embed` as a default method that throws `NO_ADAPTER`. First implementation: NVIDIA (OpenAI-compatible `/embeddings`, `input_type` passage or query). Optionally OpenAI and Gemini. Same retries, breaker and secret handling as chat; the text being embedded is never logged.

**Indexing step (R-08).** After chunking, the worker sets the version to `READY` as today and queues an **indexing job** (same table, new job type) or continues in the same job after a successful chunk write. Default: continue in the same job in a second short transaction, in batches (default 32 chunks per call), checking dimension and count, writing vectors only while the lease is owned. Transient gateway errors are retried with the existing backoff; permanent ones (auth failed, bad request, dimension mismatch) fail the version with a safe code (`EMBEDDING_FAILED`, `EMBEDDING_DIMENSION_MISMATCH`, `EMBEDDING_NOT_CONFIGURED`).

**Re-index.** `POST /documents/{id}/retry` already exists for failed versions; add `POST /knowledge-bases/{kb}/reindex` (admin) that deletes vectors of that base and queues indexing again. Archived documents are skipped.

**Query path for EPIC-07 (R-05).** A repository method `nearestChunks(tenant, kbIds, queryVector, limit)` that filters on tenant, knowledge base, ACTIVE document and current version **inside the SQL**, with cosine distance. Tested against synthetic vectors; no endpoint.

**Usage (R-07).** Token counts from the provider are stored on the embeddings rows and logged as numbers only; billing tables are EPIC-10.

**API and screens.** Document responses gain `INDEXED` and a new error code text. Customer Studio: processing badge and filter know `INDEXED`; the knowledge base page shows which embedding model it uses, lets an owner or admin choose one (from the tenant's enabled embedding models with 1024 dimensions) and start a re-index. Admin UI: no change, except that an administrator must be able to add an embedding model to the catalogue (it already supports this).

**Security.** The embedding provider receives document text. This must be visible: the model catalogue already records the provider, and the completion report will state that chunk text leaves the platform for that provider (a data-processing question for each customer; **needs you** for real customer data). Chunk text and vectors never appear in logs or audit details. Keys stay `env:NAME` in the local profile.

## 5. Decisions (my default is the first option; reply "approve defaults" or list changes)
| # | Decision | Default | Alternatives |
|---|---|---|---|
| F-01 | pgvector as the vector store | Yes | A separate vector database (not in the architecture) |
| F-02 | Dimension handling | One `vector(1024)` column now; other sizes need a migration | Several tables now |
| F-03 | First embedding provider | NVIDIA (`nv-embedqa-e5-v5`, 1024) | OpenAI or Gemini first (not testable by you today) |
| F-04 | Extra providers' embeddings (OpenAI, Gemini) | Build code, flag as not verified live | Postpone |
| F-05 | Where the model is chosen | Per knowledge base, locked once vectors exist | Per tenant |
| F-06 | Search index | Exact search only; HNSW later after measurement | Add HNSW now |
| F-07 | Indexing runs | Inside the same ingestion job, in batches of 32 | Separate job type |
| F-08 | Document without a model chosen | Stays `READY`, indexed later when a model is set | Block upload |
| F-09 | Re-index | Admin action per knowledge base | Per document only |
| F-10 | Internal similarity query | Built and tested, no public endpoint | Public search endpoint now |
| F-11 | Studio | Model choice, `INDEXED` status, re-index button | Backend only |
| F-12 | Text leaves the platform to the provider | Documented; not blocked | Per-tenant consent flag |

## 6. Phases
1. This analysis. 2. Database (extension, `chunk_embeddings`, `INDEXED`, KB model column, grants, RLS, migration IT). 3. Backend: gateway `embed` + NVIDIA adapter, indexing step, re-index, similarity query, tests. 4. Customer Studio changes. 5. Verification, completion report, API spec.

## 7. Before Phase 2 I need from you
- The result of `SELECT * FROM pg_available_extensions WHERE name = 'vector';` on your local PostgreSQL, and whether `sp3_migrator` may create the extension (a superuser can run `CREATE EXTENSION vector;` once in `SP3AIFoundry` to make that independent of the role).
- Confirmation that you have an NVIDIA embedding model available on your key (the same key as chat normally works).
