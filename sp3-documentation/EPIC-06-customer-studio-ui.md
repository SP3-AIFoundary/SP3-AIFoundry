# EPIC-06 Customer Studio: embedding model, indexing status, re-index

Scope: Customer Studio only (`sp3-customer-studio-ui`). No Admin UI change.

## What the user sees

Knowledge base detail page, new **Embedding** panel above the documents list:

- Current embedding model (name, provider, 1024 dimensions), or a warning when none is chosen or the chosen model is no longer usable.
- Counts: indexed, waiting, being read, failed.
- **Save model** (only while no document is indexed). Once vectors exist the model is locked.
- **Re-index...** opens a dialog (optionally pick a different model) and calls the re-index API.
- While documents are waiting or processing and a usable model is chosen, the panel polls the status; the documents list also keeps refreshing READY rows until they become INDEXED.

Documents list and detail: new status label **Indexed** (same success badge as Ready). A READY document with a chosen model is shown as waiting for indexing; the "being processed" note is not shown for INDEXED.

## Permissions

| Action | Permission |
|---|---|
| See panel status | `TENANT_KB_READ` (existing) |
| Choose model, re-index | `TENANT_KB_MANAGE` (existing) |
| List embedding models in the chooser | `TENANT_MODEL_READ` (existing) |

No new permission. The UI hides controls it cannot use; the server enforces everything.

## API used

`GET /knowledge-bases/{id}/embedding`, `PUT /knowledge-bases/{id}/embedding-model` (If-Match), `POST /knowledge-bases/{id}/reindex` (If-Match), `GET /models?purpose=EMBEDDING`.
Errors `EMBEDDING_MODEL_LOCKED`, `EMBEDDING_MODEL_REQUIRED`, `KB_ARCHIVED` and a stale ETag get plain-language messages (`embeddingProblemView`).

## Tests added

`embedding-panel.spec.ts`, `embedding.api.spec.ts`, `documents/indexing.spec.ts`, plus an assertion in `kb-detail.page.spec.ts`.

## Not verified

Not run in a browser against the live service; not checked with a screen reader. Real provider embeddings have not been called yet from this UI.
