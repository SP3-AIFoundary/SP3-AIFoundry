# EPIC-06 completion report: embeddings and vector indexing

Status: **database, backend and Customer Studio verified by your runs (`mvn clean verify`, `npm test` all green). Real embedding calls to NVIDIA or OpenAI have NOT been verified live.** Read section 2.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| R-01 / FR-RAG-002 embeddings with a configured model | Done through the gateway (`ModelGateway.embed`). NVIDIA and OpenAI adapters; Gemini and Anthropic return `NO_ADAPTER`. Provider calls not yet live-verified | `EmbeddingModels`, `DocumentIndexer`, adapters |
| R-02 model code and embedding version with every vector | Done (`embedding_model_code`, `embedding_version` default `v1`, `token_count`) | V20 `chunk_embeddings` |
| R-03 no mixed dimensions | Done: one `vector(1024)` column; a knowledge base can only use a 1024-dimension model (database trigger and service check) | V20, `EmbeddingModels` |
| R-04 exact search first | Done: no vector index; HNSW only after measurement | `ChunkSearchRepository` |
| R-05 filters inside the query | Done: tenant, listed ACTIVE knowledge bases, ACTIVE documents, current version only. Per-user document permissions come with EPIC-07 | `ChunkSearchRepository`, `EmbeddingIndexingIT` |
| R-06 re-embed when the model changes | Done as admin re-index per knowledge base (deletes vectors, versions back to `READY`) | `POST /knowledge-bases/{id}/reindex` |
| R-07 token counts captured | Partly: counted, audited per document (`INDEXING_COMPLETED`); not stored per chunk and no cost record (EPIC-10) | `DocumentIndexer` |
| R-08 status `INDEXED` | Done; shown in Studio | V20, Studio |
| R-09 credentials server-side only | Done: same secret resolution as chat; no keys, text or vectors in logs or audit | gateway, audit |
| F-11 Studio screens | Done: model choice, counts, `INDEXED` label, re-index dialog | `features/knowledge/embedding-panel` |
| Public search endpoint | **Not in this epic** (F-10): EPIC-07 | |
| Tenant isolation | Tenant from the token only; composite tenant keys; row-level security on `chunk_embeddings` | V20, V21 |

## 2. Evidence
- **Database (V20, V21):** 90 new SQL checks and the 93 EPIC-05 checks passed on PostgreSQL 16 in my sandbox, using `real[]` in place of `vector(1024)` because pgvector is not installed there. On your machine `EmbeddingSchemaMigrationIT` then exercised the real extension, the size check and the vector operators: green.
- **Backend:** your first `mvn clean verify` after phase 3 ran 158 tests with 3 errors, all in my new `EmbeddingIndexingIT`: it read a column `details` that does not exist (`details_json`). Fixed in `phase3-fix-1`; you then reported all green.
- **Customer Studio:** your first `npm test` ran 171 tests, 1 failed: my test expected an immediate status request after saving a model, but the panel checks on a timer. Test corrected in `phase4-fix-1`; you then reported all green. You then reported all green; I did not see the `npm run build` output separately.
- Tests written: `EmbeddingSchemaMigrationIT` (6), `EmbeddingAdaptersTest`, `GatewayEmbeddingTest`, `IndexingRulesTest` (unit), `EmbeddingIndexingIT` (6 scenarios: indexing and batching, model rules and lock, re-index, failures and retry, documents not due, search filters); Studio specs `embedding-panel.spec.ts`, `embedding.api.spec.ts`, `documents/indexing.spec.ts`, and an added check in `kb-detail.page.spec.ts`.
- **Not tested anywhere:**
  - Real NVIDIA or OpenAI embedding calls. The wire format was tested only against a local fake server; the integration tests use a fake provider that returns one-hot vectors, so retrieval quality is unmeasured.
  - Studio against a running service in a browser; screen-reader accessibility.
  - Search speed with real volumes (no index, exact scan).
  - Load and concurrency; an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V20__embeddings_and_indexing.sql`, `V21__embedding_grants_and_row_level_security.sql` |
| Backend | `aimodel/gateway` (embedding request, result, adapters), `aimodel/EmbeddingModels`, `document/` (indexer, worker, repositories, `ChunkSearchRepository`), `knowledge/` (three endpoints) |
| Customer Studio | `features/knowledge/embedding-panel.*`, changes to `knowledge.*`, `kb-detail.page.*`, `features/documents/*`, `styles.css` |
| API spec | `EPIC-06-api-spec.md` |
| Other docs | `EPIC-06-analysis-and-plan.md`, `EPIC-06-decisions-and-database.md`, `EPIC-06-backend-embeddings.md`, `EPIC-06-customer-studio-ui.md` |
| Patches (in order) | `phase1-analysis`, `phase2-database`, `phase3-backend`, `phase3-fix-1`, `phase4-customer-studio-embedding`, `phase4-fix-1`, `phase5-docs` |

### File list
- Database: 2 migrations; `EmbeddingSchemaMigrationIT` (new).
- Backend (new): `EmbeddingModels`, `EmbeddingRequest`, `EmbeddingResult`, `IndexingProperties`, `IndexingRepository`, `DocumentIndexer`, `IndexingWorker`, `VectorText`, `ChunkSearchRepository`; tests `EmbeddingAdaptersTest`, `GatewayEmbeddingTest`, `IndexingRulesTest`, `EmbeddingIndexingIT`.
- Backend (changed): `ModelGateway`, `ProviderAdapter`, `DefaultModelGateway` (shared call path for chat and embed), `OpenAiCompatibleAdapter`, `NvidiaAdapter`, `DocumentRepository` (a new ready version resets its index columns), `KnowledgeBaseController`, `KnowledgeBaseService`, `KnowledgeBaseRepository`, `KnowledgeDtos`.
- Customer Studio (new): `embedding-panel.ts`, `.html`, `.spec.ts`, `embedding.api.spec.ts`, `documents/indexing.spec.ts`. (changed): `document.models.ts`, `document.text.ts`, `documents-section.ts`, `document-detail.page.html`, `knowledge.api.ts`, `knowledge.models.ts`, `knowledge.text.ts`, `kb-detail.page` (ts, html, spec), `styles.css`.
- No earlier epic's behaviour changed except the places above, which exist to support indexing.

## 4. Known limitations
1. Only 1024-dimension models. Another size needs a new migration and a full re-index.
2. NVIDIA and OpenAI embeddings only, neither verified live. Gemini and Anthropic: none.
3. Exact search only; may be slow on large knowledge bases until HNSW is added after measuring.
4. Chunk text is sent to the embedding provider (see F-12).
5. Token usage is audited per document, not stored per chunk and not billed (EPIC-10).
6. A disabled model leaves documents `READY` (the status shows `modelUnavailable`). A provider key problem fails documents with `EMBEDDING_NOT_CONFIGURED`; they need a manual retry.
7. The model is locked once vectors exist; changing it means a re-index of the whole knowledge base (no per-document re-index).
8. Re-index deletes vectors first; search on that knowledge base returns nothing until indexing finishes again.
9. Queries are embedded by the retrieval code that EPIC-07 will add; the internal search has no endpoint.
10. Studio follows progress by polling; no push updates.

## 5. Decisions
F-01 to F-12 were taken with my recommended defaults ("take your defaults", 2026-12-20): pgvector; one `vector(1024)` column; NVIDIA `nv-embedqa-e5-v5` first; OpenAI built but unverified; model per knowledge base, locked once vectors exist; exact search; document without a model stays `READY`; admin re-index per knowledge base; internal search without endpoint; Studio screens; embedding text leaving the platform documented, not blocked.
- **One deviation from F-07:** indexing is driven by state (a worker sweep of `READY` versions) instead of running inside the ingestion job, because a model can be chosen after documents are already `READY`. Documented in `EPIC-06-decisions-and-database.md`.
- **F-12 is yours to confirm:** whether sending chunk text to an external embedding provider is acceptable for real customer data. If not, options are a per-tenant consent flag or a provider hosted inside your environment.
- Choosing a model and re-indexing use the existing `TENANT_KB_MANAGE`; no new permission.
- Still open from earlier: **C-13** (tenant choice at sign-in) and **C-14** (invitation link per user type).

## 6. Setup
- **Once, as a database superuser, in `SP3AIFoundry`:** `CREATE EXTENSION IF NOT EXISTS vector;` (pgvector is not a trusted extension, so `sp3_migrator` cannot create it). Then Flyway applies V20 and V21 on start.
- Integration tests: the user in `SP3_TEST_PG_USER` must be allowed to create the extension (a superuser is). Set `SP3_TEST_PG_URL`, `SP3_TEST_PG_USER`, `SP3_TEST_PG_PASSWORD`, then `mvn clean verify`.
- Settings (all optional, prefix `sp3.indexing.`): `enabled`, `poll-millis`, `batch-size`, `max-attempts`, `lease-seconds`, `backoff-seconds`.
- To try it: make sure a tenant has an enabled EMBEDDING model whose provider key is set (for NVIDIA: `nvidia/nv-embedqa-e5-v5`). In Customer Studio open a knowledge base, choose the model under Embedding, and watch documents go from Ready to Indexed. Without a working key, documents will fail with `EMBEDDING_NOT_CONFIGURED`, which is the expected result.
- Studio: `cd sp3-customer-studio-ui && npm install && npm test && npm run build && npm start`.

## 7. Still outstanding
- **Live check of NVIDIA embeddings with your key** (not yet run). Until then the provider path is verified only against a fake.
- **Rotate the database password that is in git history.**
- Independent security review of the authentication code before production.
- EPIC-03: Secret Manager resolver; live tests of OpenAI, Anthropic and Gemini; its completion report still says NVIDIA was not tested live (it was, 2026-12-17, ok in 1660 ms); leftover disabled `PRVD_NVIDIA` entries (harmless).
- Real PDF and DOCX sample files, requested during EPIC-05, not yet received.
