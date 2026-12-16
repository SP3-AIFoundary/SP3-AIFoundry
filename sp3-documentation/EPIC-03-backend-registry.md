# EPIC-03 Phase 3a: model registry backend

Status: written, **not yet executed**. Run `mvn clean verify`; the new test is `ModelRegistryApiIT`.

## Endpoints (all under /api/v1)

| Method and path | Permission | Notes |
|---|---|---|
| GET, POST /platform/model-providers | PLATFORM_MODEL_READ or MANAGE / MANAGE | |
| GET, PATCH /platform/model-providers/{id} | read / MANAGE | PATCH needs If-Match |
| POST .../approval | PLATFORM_MODEL_MANAGE | records who, when, note (B-10) |
| PATCH .../status | PLATFORM_MODEL_MANAGE | ACTIVE needs approval and a secret reference |
| PUT .../secret-reference | PLATFORM_MODEL_MANAGE | stores a reference name only |
| GET, POST /platform/models; GET, PATCH /platform/models/{id} | read / MANAGE | |
| PUT /platform/models/{id}/price, PATCH .../status | PLATFORM_MODEL_MANAGE | prices are admin-entered estimates |
| GET, PUT /tenants/{tenantId}/model-access | PLATFORM_TENANT_MODEL_MANAGE | explicit allow-list per tenant and purpose (B-05) |
| GET /models?purpose= | TENANT_MODEL_READ | tenant comes from the token only; no prices, no secret reference |

## Rules
- Every platform write re-checks in the database that the caller is an active platform user, then sets the RLS platform scope.
- Updates require If-Match (428 IF_MATCH_REQUIRED, 400 INVALID_IF_MATCH, 409 *_VERSION_CONFLICT).
- Secret references: Secret Manager path, or `env:NAME` in the `local` profile only. A pasted key is refused and never echoed or logged. Audit details hold only the scheme.
- Tenant access: tenant not CLOSED, model supports the purpose, enabling needs ACTIVE model and ACTIVE provider. Disabling is always allowed.
- Price: all null clears; else currency ISO-3, asOf not in the future, scale <= 6.

## Error codes
PROVIDER_CODE_CONFLICT, MODEL_CODE_CONFLICT, PROVIDER_VERSION_CONFLICT, MODEL_VERSION_CONFLICT, PROVIDER_NOT_APPROVED, PROVIDER_SECRET_MISSING, PROVIDER_NOT_ACTIVE, MODEL_NOT_ACTIVE, TENANT_CLOSED.

## Audit events
MODEL_PROVIDER_CREATED/UPDATED/APPROVED/ACTIVATED/DISABLED/SECRET_REF_SET, MODEL_CREATED/UPDATED/PRICE_CHANGED/STATUS_CHANGED, TENANT_MODEL_ACCESS_CHANGED.

## Limitations
- No gateway, secret resolver or provider adapters yet (slice 3b and later). Nothing calls a provider.
- Tenant `config_json` is not exposed.
- No existing source or properties files changed.
