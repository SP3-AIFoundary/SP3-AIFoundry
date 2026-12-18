# EPIC-03 API specification

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controllers; a generated OpenAPI file has **not** been exported. Responses never contain a secret value.
Changes to a provider or model need `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED` if missing, 400 `INVALID_IF_MATCH` if malformed, 409 on a stale version). Reads return the version as `ETag`.

## Providers (`/platform/model-providers`)
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/platform/model-providers` | PLATFORM_MODEL_READ or MANAGE | | 200 list of provider | |
| POST `/platform/model-providers` | PLATFORM_MODEL_MANAGE | `{code, name, [connectTimeoutMs, readTimeoutMs, maxRetries, breakerFailureRatePercent, breakerOpenSeconds]}` | 201 | 409 `PROVIDER_CODE_CONFLICT`; 400 validation |
| GET `/platform/model-providers/{id}` | read | | 200 + ETag | 404 |
| PATCH `/platform/model-providers/{id}` | MANAGE | any of name and the five settings | 200 | 409 `PROVIDER_VERSION_CONFLICT` |
| POST `.../approval` | MANAGE | `{note?}` | 200 | 409 version conflict |
| PATCH `.../status` | MANAGE | `{status: ACTIVE or DISABLED}` | 200 | 409 `PROVIDER_NOT_APPROVED`, `PROVIDER_SECRET_MISSING` |
| PUT `.../secret-reference` | MANAGE | `{secretReference}` (a name, never a key) | 200 | 400 on a bad format (value not echoed) |

Provider fields: `providerId, code, name, status, connectTimeoutMs, readTimeoutMs, maxRetries, breakerFailureRatePercent, breakerOpenSeconds, approved, approvedBy, approvedAt, approvalNote, secretConfigured, secretReference, createdAt, updatedAt, version`.

## Catalogue (`/platform/models`)
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/platform/models?providerId&status&purpose&q&page&size` | read | | 200 page | |
| POST `/platform/models` | MANAGE | `{providerId, modelCode, displayName, supportsChat, supportsEmbedding, supportsStreaming, supportsStructuredOutput, [contextWindowTokens, maxOutputTokens, embeddingDimensions, notes]}` | 201 | 409 `MODEL_CODE_CONFLICT`; 400 |
| GET `/platform/models/{id}` | read | | 200 + ETag | 404 |
| PATCH `/platform/models/{id}` | MANAGE | displayName, supportsStreaming, supportsStructuredOutput, contextWindowTokens, maxOutputTokens, notes | 200 | 409 `MODEL_VERSION_CONFLICT` |
| PUT `.../price` | MANAGE | `{inputPricePerMillion, outputPricePerMillion, currency, asOf}` (all null clears) | 200 | 400 |
| PATCH `.../status` | MANAGE | `{status}` | 200 | 409 version conflict |

Immutable after creation: provider, model code, chat flag, embedding flag, embedding size.

## Tenant access
| Method and path | Permission | Request | Success | Specific errors |
|---|---|---|---|---|
| GET `/tenants/{tenantId}/model-access` | PLATFORM_TENANT_MODEL_MANAGE | | 200 list | 404 tenant |
| PUT `/tenants/{tenantId}/model-access` | PLATFORM_TENANT_MODEL_MANAGE | `{modelId, purpose: CHAT or EMBEDDING, enabled}` | 200 | 409 `TENANT_CLOSED`, `MODEL_NOT_ACTIVE`, `PROVIDER_NOT_ACTIVE`; 400 if the model does not support the purpose |
| GET `/models?purpose=` | TENANT_MODEL_READ (owner, admin) | | 200 list: `modelId, provider, displayName, purpose, supportsStreaming, supportsStructuredOutput, contextWindowTokens, maxOutputTokens, embeddingDimensions` | tenant taken from the token only; no prices, no secret reference |

## Audit events
MODEL_PROVIDER_CREATED, _UPDATED, _APPROVED, _ACTIVATED, _DISABLED, _SECRET_REF_SET (scheme only, never the reference); MODEL_CREATED, _UPDATED, _PRICE_CHANGED, _STATUS_CHANGED; TENANT_MODEL_ACCESS_CHANGED.
