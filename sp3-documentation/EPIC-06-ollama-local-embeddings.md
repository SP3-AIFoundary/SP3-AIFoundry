# Local embeddings with Ollama (local profile only)

Status: **adapter and unit tests written; not yet run against your Ollama** (I have no Ollama or Maven here). The wire format is Ollama's OpenAI-compatible `/v1/embeddings`; the test plays that format over HTTP, it does not prove your Ollama accepts it. Please run the check in step 2.

## Why not nomic-embed-text
The platform stores exactly 1024 numbers per chunk (`vector(1024)`). `nomic-embed-text` returns 768, so it cannot be chosen. Use a 1024-size model: **`bge-m3`** (multilingual, long context) or `mxbai-embed-large`.

## What was added
- `OllamaAdapter` (provider code `OLLAMA`): reuses the OpenAI-compatible adapter. Embeddings and chat. Only exists in the `local` profile.
- Address: `sp3.gateway.ollama.base-url`, default `http://localhost:11434`. It is operator configuration; no tenant or browser can set it.
- Chunk text and questions stay on your laptop with this provider (relevant to open item F-12).

## Setup (Windows, PowerShell)
1. `ollama pull bge-m3`
2. Check the size is 1024 (it must print 1024):
   `(Invoke-RestMethod http://localhost:11434/v1/embeddings -Method Post -ContentType 'application/json' -Body '{"model":"bge-m3","input":["SP3 AI Foundry"]}').data[0].embedding.Count`
3. Ollama needs no key, but the platform needs a secret reference to activate a provider. Set any harmless value, then restart IntelliJ so the run configuration sees it:
   `setx OLLAMA_API_KEY "not-used"`
4. Start the service with the `local` profile (as now).
5. Admin UI:
   - **Providers**: register code `OLLAMA`, name `Ollama (local)`; record approval; set secret reference `env:OLLAMA_API_KEY`; activate.
   - **Models**: new model, provider `OLLAMA`, code `bge-m3`, display name `bge-m3 (Ollama)`, purpose Embedding, dimensions `1024`; activate. Prices can stay empty (cost shows as unknown).
   - **Tenant, Model access**: enable `bge-m3 (Ollama)` for Embedding.
6. Customer Studio: open the knowledge base, choose that embedding model. If the knowledge base already holds vectors from another model, use **re-index** (the platform refuses to mix models in one knowledge base).

## Limits
- Not available outside the `local` profile, on purpose.
- `nomic-embed-text` and other non-1024 models are refused by the catalogue; supporting 768 would need a database migration and re-embedding of everything.
- Quality of bge-m3 on your documents is unmeasured.
