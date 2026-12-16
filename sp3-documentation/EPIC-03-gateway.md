# EPIC-03 Phase 3b: model gateway core

Decisions A-19..A-22, B-06 and B-09 were confirmed by the owner on 2026-12-16 ("Confirm all"). B-01..B-12 stay as recommended.

Package `com.sp3.foundry.platform.aimodel.gateway`. New files only; no existing file, migration or property changed.

## Parts
| Class | Role |
|---|---|
| `ModelGateway` / `DefaultModelGateway` | The only way platform code calls a provider (B-01). Resolves the secret, calls the adapter, retries, applies the breaker. |
| `ProviderAdapter` | SPI, one per provider. Owns the HTTP call and the timeouts; maps provider errors to `GatewayException`. **No adapter exists yet.** |
| `SecretResolver`, `EnvSecretResolver` | `env:NAME`, `local` profile only. Anything else gives `SECRET_UNAVAILABLE`. |
| `Credential` | Holds the secret; `toString()` is redacted. |
| `CircuitBreaker` | Per provider; last 20 outcomes, needs 10 before opening; one trial call when half-open. |
| `GatewayErrorCode` | TIMEOUT, PROVIDER_UNAVAILABLE, RATE_LIMITED, AUTH_FAILED, BAD_REQUEST, SECRET_UNAVAILABLE, NO_ADAPTER, CIRCUIT_OPEN, PROVIDER_ERROR |

## Behaviour (B-09 values come from the provider row)
- Attempts = 1 + maxRetries (default 3). Only TIMEOUT, PROVIDER_UNAVAILABLE and RATE_LIMITED are retried. Backoff 200 ms doubling, capped at 2 s, plus up to 25% jitter.
- TIMEOUT and PROVIDER_UNAVAILABLE count towards the breaker; RATE_LIMITED, AUTH_FAILED and BAD_REQUEST do not.
- Logs carry provider code, model code, attempt and error code only. Never the secret reference, secret, prompt or reply.
- Result carries content, token usage, provider, model and latency. Storing usage is EPIC-10 (B-07).

## Not done
- **Google Secret Manager resolver.** It needs a new Maven dependency (or a hand-written REST client), so it needs your approval. Until then a `projects/...` reference gives `SECRET_UNAVAILABLE`.
- **OpenAI and Gemini adapters**, streaming, embeddings, the test-connection endpoint, and the lookup that builds a `GatewayTarget` from a tenant's enabled model. These need your provider keys.
- Breaker state is per application instance (in memory).

## Tests
`CircuitBreakerTest`, `EnvSecretResolverTest`, `DefaultModelGatewayTest`: plain unit tests. The scripted provider is a test-only class and proves only the gateway's own logic.
