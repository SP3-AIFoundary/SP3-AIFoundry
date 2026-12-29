# EPIC-10 Phase 3: backend notes

Status: written, **not yet run** by the author (no Maven in the authoring sandbox). Pure rules were run in a harness; the integration tests need your `mvn clean verify`.

## What was added
- `subscription` package: plans, a tenant's subscription, effective limits, quota checks, limit rules.
- `usage` package: usage recording (ids, counts, codes only), cost estimate, reports from `usage.usage_daily`.
- Checks wired into: document upload, user invite/reinvite/activate, knowledge base create/restore, assistant create/restore, chat ask and retry, retrieval, background indexing.

## Endpoints
| Method and path | Permission |
|---|---|
| `GET /api/v1/subscription` | TENANT_SUBSCRIPTION_READ |
| `GET /api/v1/usage/summary`, `/breakdown` | TENANT_USAGE_READ |
| `GET /api/v1/usage/me` | any signed-in user (own numbers only) |
| `GET, POST /api/v1/platform/plans`, `GET, PUT /api/v1/platform/plans/{id}` | PLATFORM_PLAN_MANAGE |
| `GET, PUT /api/v1/platform/tenants/{tenantId}/subscription` | PLATFORM_PLAN_MANAGE |
| `GET /api/v1/platform/usage/summary`, `/breakdown` | PLATFORM_USAGE_READ |

Updates use `If-Match` with the ETag. Breakdown by `day|user|assistant|model|kind` (tenant) or `tenant|model|day|kind` (platform). Default period is month to date, at most 366 days.

## Error codes
`QUOTA_EXCEEDED` (409, detail `limit`), `RATE_LIMIT_EXCEEDED` (429 with `Retry-After`), `SUBSCRIPTION_SUSPENDED` (403), `USER_LIMIT_REACHED`, `KB_LIMIT_REACHED`, `ASSISTANT_LIMIT_REACHED`, `DOCUMENT_QUOTA_EXCEEDED` (409), plan errors `PLAN_CODE_EXISTS`, `DEFAULT_PLAN_PROTECTED`, `PLAN_IN_USE`, `PLAN_RETIRED`, `PLAN_NOT_FOUND`, `SUBSCRIPTION_VERSION_CONFLICT`, `TENANT_CLOSED`. Indexing failures show `QUOTA_EXCEEDED` or `SUBSCRIPTION_SUSPENDED` as the document's error code.

## Design points to confirm
1. **Platform ceilings stay.** `sp3.documents.max-documents-per-tenant`, `max-bytes-per-tenant` and `sp3.assistants.max-per-tenant` remain an operator safety net; the smaller of plan and ceiling applies.
2. **New tenants get no subscription row.** They use the DEFAULT plan until a platform admin assigns one (U-03).
3. **Retry admission** records no assistant id (the retry request carries none).
4. **Connection tests** (kind TEST) are platform operations without a tenant and are not recorded.
5. **Resource blocks** (documents, users, KBs, assistants) are not audited; blocked model requests are recorded as REJECTED usage rows.
6. Token allowances are checked before a request and recorded after it, so one request can run past the allowance (U-07).

## Audit actions (ids, codes and limit names with old -> new numbers only)
`PLAN_CREATED`, `PLAN_UPDATED`, `PLAN_RETIRED`, `SUBSCRIPTION_ASSIGNED`, `SUBSCRIPTION_CHANGED`.
