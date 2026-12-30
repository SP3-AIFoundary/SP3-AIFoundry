# EPIC-10 API specification: plans, subscription and usage

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controllers; a generated OpenAPI file has **not** been exported (the running service publishes one through springdoc).
There is no tenant parameter on tenant endpoints: the tenant comes from the verified token. Platform endpoints need a platform operator and are re-checked in the database.
Changes use `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED`, 400 `INVALID_IF_MATCH`, 409 `SUBSCRIPTION_VERSION_CONFLICT`). Reads of a plan or a subscription return the version as `ETag` and in `version`.

## Permissions
| Permission | Held by |
|---|---|
| `PLATFORM_PLAN_MANAGE` | platform administrator |
| `PLATFORM_USAGE_READ` | platform administrator |
| `TENANT_SUBSCRIPTION_READ` | tenant owner, tenant administrator |
| `TENANT_USAGE_READ` | tenant owner, tenant administrator |
`GET /usage/me` needs no permission beyond being signed in to a tenant.

## Endpoints: tenant
| Method and path | Request | Success | Errors |
|---|---|---|---|
| GET `/subscription` | | 200 `SubscriptionView` | 403 |
| GET `/usage/summary?from&to` | dates `YYYY-MM-DD`; default: this month so far; at most 366 days | 200 `Summary` | 400 `VALIDATION_FAILED` (from after to, too long, bad date); 403 |
| GET `/usage/breakdown?by&from&to` | `by` = `day` (default), `user`, `assistant`, `model`, `kind` | 200 `Breakdown` | 400 (also an unknown `by`); 403 |
| GET `/usage/me?from&to` | | 200 `MyUsage` (the caller's own totals only) | 400 |

## Endpoints: platform
| Method and path | Request | Success | Errors |
|---|---|---|---|
| GET `/platform/plans?status` | `status` = `ACTIVE`, `RETIRED`, `ALL` (default) | 200 list of `Plan` | 403 |
| POST `/platform/plans` | `{code, name, description?, limits}` | 201 + ETag `Plan` | 400; 409 `PLAN_CODE_EXISTS` |
| GET `/platform/plans/{id}` | | 200 + ETag `Plan` | 404 `PLAN_NOT_FOUND` |
| PUT `/platform/plans/{id}` | `{name?, description?, limits?, status?}`, If-Match. `limits`, when sent, replaces the whole object | 200 + new ETag `Plan` | 400; 404; 409 `SUBSCRIPTION_VERSION_CONFLICT`, `DEFAULT_PLAN_PROTECTED`, `PLAN_IN_USE` |
| GET `/platform/tenants/{tenantId}/subscription` | | 200 `TenantSubscription` (ETag unless `fallback`) | 404 tenant not found |
| PUT `/platform/tenants/{tenantId}/subscription` | `{planId, status?, limitOverrides?}`; If-Match required once the tenant has a subscription | 200 + ETag `TenantSubscription` | 400; 404; 409 `PLAN_RETIRED`, `SUBSCRIPTION_VERSION_CONFLICT`, `TENANT_CLOSED`; 428 |
| GET `/platform/usage/summary?tenantId&from&to` | | 200 `Summary` | 400; 403 |
| GET `/platform/usage/breakdown?tenantId&by&from&to` | `by` = `tenant` (default), `model`, `day`, `kind`. `user` and `assistant` are refused (400): the platform never sees them | 200 `Breakdown` | 400; 403 |

## Limit object
Keys (whole numbers 0 to 999999999999999; a key left out means no limit from that source):
`max_users`, `max_knowledge_bases`, `max_assistants`, `max_documents`, `max_storage_bytes`, `monthly_input_tokens`, `monthly_output_tokens`, `monthly_embedding_tokens`, `requests_per_minute_per_user`, and `overage_policy` (`BLOCK` default or `ALLOW`). Unknown keys, negative or fractional numbers are 400.

## Fields
- **Plan:** `id, code, name, description, limits, status (ACTIVE, RETIRED), subscribers, createdAt, updatedAt, version`.
- **TenantSubscription:** `tenantId, planId, planCode, planName, status (TRIAL, ACTIVE, SUSPENDED), fallback, startAt, endAt, planLimits, limitOverrides, effectiveLimits, version`. `fallback = true`: no subscription row yet, shown on DEFAULT; `version` is null.
- **SubscriptionView:** `plan{code,name}, status, fallback, startAt, endAt, overagePolicy, period{from, toExclusive}, limits[], note`. Each **LimitMeter:** `key, label, limit (null = unlimited), overridden, used (null for the rate limit), percent, level (NONE, OK, WARNING from 80 %, REACHED)`.
- **Totals:** `requests` (reached a model), `failures`, `rejections` (refused by a limit, never reached a model), `inputTokens, outputTokens, unreportedRequests` (successes where the provider sent no token counts: token totals are then a minimum), `unknownCostRequests` (no price: counted, no cost), `estimatedCost[{currency, amount}]` (per currency, never converted).
- **Summary:** `from, to, totals, note`. **Breakdown:** `by, from, to, rows[{key, label, totals}], note`. **MyUsage:** `from, to, totals`.
- Row labels: users by display name (never e-mail), assistants by name, models as `provider/model`, tenants by name. Counts for background work have the label "Background work".
- **Never stored or returned:** questions, answers, passages, feedback comments, vectors, instructions, credentials.

## What the limits do
| Limit | Checked when | Refusal |
|---|---|---|
| `max_users` | invite, re-invite of a deactivated person, reactivation | 409 `USER_LIMIT_REACHED` |
| `max_knowledge_bases` | create, restore | 409 `KB_LIMIT_REACHED` |
| `max_assistants` | create, restore | 409 `ASSISTANT_LIMIT_REACHED` |
| `max_documents`, `max_storage_bytes` | upload | 409 `DOCUMENT_QUOTA_EXCEEDED` |
| `monthly_input_tokens`, `monthly_output_tokens` | before a chat question or retry (the check happens before the request, the tokens are recorded after it, so one request can pass the number by its own size) | 409 `QUOTA_EXCEEDED`, detail `limit` names the key; skipped when `overage_policy` is `ALLOW` |
| `monthly_embedding_tokens` | before a chat question (its question is embedded), before a retrieval test, and before each indexing batch | 409 `QUOTA_EXCEEDED`; during indexing the document ends `FAILED` with error code `QUOTA_EXCEEDED` |
| `requests_per_minute_per_user` | chat question, retry, retrieval test | 429 `RATE_LIMIT_EXCEEDED` with `Retry-After` (seconds) |
| subscription `SUSPENDED` | uploads and every model request | 403 `SUBSCRIPTION_SUSPENDED` (indexing: document `FAILED`, code `SUBSCRIPTION_SUSPENDED`); reading and deleting still work |

The effective limit is the plan's number with the tenant's override on top, then the smaller of that and the platform ceilings in the configuration (`sp3.documents.max-documents-per-tenant`, `sp3.documents.max-bytes-per-tenant`, `sp3.assistants.max-per-tenant`). The month is the calendar month in UTC.
The checks that must not race (users, knowledge bases, assistants, documents, rate limit, token allowance) run under a per-tenant advisory lock in the same transaction as the change.

## Audit actions (ids, codes and limit names with "old -> new" numbers only)
`PLAN_CREATED`, `PLAN_UPDATED`, `PLAN_RETIRED`, `SUBSCRIPTION_ASSIGNED`, `SUBSCRIPTION_CHANGED`. Model requests are recorded in `usage.usage_records` (append-only), not in the audit log; a refused model request is a `REJECTED` record.
