# EPIC-03: provider adapters and connection test

Package `com.sp3.foundry.platform.aimodel.gateway` (plus the connection test in `aimodel`). No new dependency, configuration, or migration. Google Secret Manager is deliberately postponed (the application runs locally for now); `env:NAME` references work in the `local` profile.

| Provider code | Class | Call |
|---|---|---|
| `OPENAI` | `OpenAiAdapter` | `POST https://api.openai.com/v1/chat/completions`, bearer key, `max_completion_tokens` |
| `NVIDIA` | `NvidiaAdapter` | `POST https://integrate.api.nvidia.com/v1/chat/completions`, bearer key (NVIDIA API key), `max_tokens`, **`stream:false` sent explicitly** (NVIDIA's reference says streaming is on by default). Nemotron 3 Ultra model code: `nvidia/nemotron-3-ultra-550b-a55b` |
| `ANTHROPIC` | `AnthropicAdapter` | `POST https://api.anthropic.com/v1/messages`, headers `x-api-key` and `anthropic-version: 2023-06-01`; system messages joined into `system`; `max_tokens` always sent (1024 if the caller sets none) |
| `GEMINI` | `GeminiAdapter` | `POST https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`, key in header `x-goog-api-key` (never in the URL) |

`OpenAiAdapter` and `NvidiaAdapter` share `OpenAiCompatibleAdapter`; all share `HttpJsonAdapter` (timeouts, no redirects, status mapping). Gateway behaviour (retries, breaker, error codes) is in `EPIC-03-gateway.md`.

## Using Nemotron 3 Ultra locally
1. Get an NVIDIA API key from build.nvidia.com and put it in an environment variable of the process that starts the service, for example `NVIDIA_API_KEY`. Never put it in a file in the repository.
2. Start the service with the `local` profile.
3. In Providers: register provider code `NVIDIA`; record the approval; set the secret reference to `env:NVIDIA_API_KEY`.
4. In Models: add `nvidia/nemotron-3-ultra-550b-a55b` for provider NVIDIA (chat). Click "Test connection".
5. Activate the provider and model, then enable the model for a tenant.
The other three work the same way with provider codes `OPENAI`, `ANTHROPIC`, `GEMINI` and your model codes from each provider's documentation.

## Connection test (B-11)
`POST /api/v1/platform/models/{id}/test-connection` (PLATFORM_MODEL_MANAGE). Sends "Reply with the single word: ok" (512 tokens max) through the gateway. Works while the provider is still disabled, needs a secret reference, chat models only. Always answers 200 with `ok`, `errorCode`, `latencyMs`, token counts; the reply text is neither returned nor stored. Audited as `MODEL_CONNECTION_TESTED` (success or failure, error code only). It uses a few tokens of your provider account, and the gateway's retries and breaker apply.

## Proven and not proven
- Proven by running the real adapter classes against a local server speaking each documented format (also written as `ProviderAdaptersTest`): paths, headers, body shape, parsing, token usage, timeouts, status mapping, key never in URL, body, or error text.
- Proven by `ModelRegistryApiIT` (needs your run): permissions, rules, error reporting, audit and secrecy of the connection-test endpoint, using a labelled test-only adapter and secret resolver.
- **Not proven:** that the real providers accept these requests today. The first test with your NVIDIA key will tell. Known risks: Nemotron's default high reasoning effort can use the whole token budget so no final answer comes back (reported as `PROVIDER_ERROR`; raise the limit or lower reasoning effort, which is not yet configurable); some OpenAI models reject `temperature`; the NVIDIA reference lists `temperature` limits (above 0, at most 1).

## Not included
Streaming, embeddings, tools and images; per-model reasoning settings; a model's token limit is not checked before the call; a new HTTP client per call; the connection-test IT creates provider code `TESTPROV`, so it needs a fresh test database each run (the test harness creates one).
