# EPIC-10 Usage, quotas and subscription: Phase 1 analysis and plan

Status: analysis only. Nothing is built. Section 5 lists the decisions with my default first. **Plan contents, limits, prices, what happens when a limit is reached, how long usage data is kept and whether anything is billed are business rules that are yours to decide.** My defaults are proposals, not facts. The prices in the consolidated documents (Starter, Business, Enterprise) are illustrative test prices for market validation, not commitments; I will not seed them as real plans.

Sources: consolidated documentation (FR-MOD-003, FR-MOD-005, FR-DOC-002, FR-USG-001 to FR-USG-003, FR-SUB-001, FR-SUB-002, the "Usage and quota enforcement" flow, the data model `subscription_plans`, `subscriptions`, `usage_records`, the platform screens Plans and Usage, the tenant screens Usage Analytics and Subscription, the security test "quota and rate-limit bypass attempts are rejected", open item O-010 metering and billing integration, the pricing risk note).

## 1. Requirements
| # | Requirement | Source |
|---|---|---|
| R-01 | Tenant model access is controlled by platform policy and by the tenant's subscription | FR-MOD-003 |
| R-02 | Every model request records provider, model, latency, token usage, status and estimated cost | FR-MOD-005, FR-USG-001 |
| R-03 | Document upload validates the tenant's quota | FR-DOC-002 |
| R-04 | Usage can be aggregated by tenant, user, assistant, model and time period | FR-USG-002 |
| R-05 | Configured quotas and rate limits are enforced; thresholds warn or block according to plan policy | FR-USG-003, flow |
| R-06 | Platform administrators define plans and allowances | FR-SUB-001 |
| R-07 | Tenant administrators see their plan and their usage | FR-SUB-002 |
| R-08 | Quota changes and plan assignments are audited | flow, audit rules |
| R-09 | Quota and rate-limit bypass attempts are rejected (tenant spoofing, concurrent requests, direct API calls) | security tests |
| R-10 | Cost is estimated from the model catalogue prices, not invented | flow |

**Not this epic:** invoicing, payment, tax or any billing system integration (O-010 is a business decision), audit screens (EPIC-11), deployment (EPIC-12), reading anyone's conversation text for "analytics" (conversations stay owner-only).

## 2. What exists and what is missing
| Exists | Missing |
|---|---|
| `ChatResult.usage` and `EmbeddingResult.inputTokens` returned by the gateway; the comments say persisting them is this epic's job | Any table or code that stores a usage record per model request |
| `messages` stores tokens, provider, model and latency per answer (EPIC-09) | Usage for embeddings (indexing and question embedding), connection tests and failed or abstained requests |
| `model_catalog` has nullable admin-entered `input_price_per_million`, `output_price_per_million`, `price_currency`, `price_as_of`; nothing seeded | Cost calculation and the "price unknown" state |
| Platform-wide document limits (1000 documents, 5 GB per tenant) and assistants per tenant (50), error codes `DOCUMENT_QUOTA_EXCEEDED`, `ASSISTANT_LIMIT_REACHED` | Per-tenant limits that come from a plan, and limits for users, knowledge bases, tokens and requests |
| Tenant statuses PENDING, ACTIVE, SUSPENDED, CLOSED; `platform.tenant_settings`; platform and tenant permission model; audit recorder; ETag and error contract; row-level security pattern | Tables `subscription_plans`, `subscriptions`, `usage_records`, aggregates; permissions for plans and usage; Admin UI and Studio screens |

## 3. Risks that need your attention first
1. **Business rules I must not invent.** Plan limits, overage behaviour (block, warn, allow and bill), the period (calendar month or subscription anniversary), and whether a tenant without a subscription may use the platform at all are all decisions (U-01 to U-06). The schema will be generic (limits as named keys) so changing a number never needs a migration.
2. **Cost figures are estimates.** Prices are admin-entered and may be missing or stale. Reports show "cost unknown" for a model without prices, never zero. Estimates are not invoices and say so on screen.
3. **Counting tokens depends on the provider.** Some providers return no usage. Then the record is stored with `tokens_reported = false` and no estimate from guessing; counts from my own tokenizer are not invented.
4. **Races.** Two simultaneous requests can both pass a "check then act" quota test. Checks that matter (documents, users, knowledge bases, assistants, rate limit) run in the same transaction as the change with a row lock on the tenant's usage counter, so they hold with several instances. Token allowances are checked before a request and recorded after it, so one request can overshoot by its own size; this is stated, not hidden (U-07).
5. **Usage accounting must never break answers silently or leak.** A failure to write a usage record is logged (no content) and surfaced in a counter; it does not delete the answer the user already paid for. Usage records hold ids, counts and codes only, never questions, answers, passages or credentials.
6. **Privacy of per-user usage.** Per-user usage is useful for chargeback and abuse detection but reveals activity. Default: tenant owners and administrators see counts per user, never content (U-09).
7. **Suspended tenants.** What a suspended or closed tenant may still do (read documents? chat?) is not defined in the documents (U-10).
8. **Pricing risk from the documents**: a flat monthly price may not cover heavy model use. This epic provides the measurement and the cap; the price is yours.
9. **Live check limits.** As in EPIC-07 and 09, tests use a fake gateway; real provider token counts are not verified until a live model works.

## 4. Proposed design (nothing built)
**Schema (migrations V28 and later, grants and row-level security separate).**
- `platform.subscription_plans(plan_id, code, name, description, limits_json, status ACTIVE|RETIRED, version, created_at, updated_at)`. `limits_json` holds named limits, for example `max_users`, `max_knowledge_bases`, `max_assistants`, `max_documents`, `max_storage_bytes`, `monthly_input_tokens`, `monthly_output_tokens`, `monthly_embedding_tokens`, `requests_per_minute_per_user`. A missing key means "no limit from the plan" only if decision U-03 says so.
- `platform.subscriptions(subscription_id, tenant_id, plan_id, status TRIAL|ACTIVE|SUSPENDED|ENDED, start_at, end_at, limit_overrides_json, version)`: at most one current subscription per tenant (partial unique index). Overrides allow a negotiated limit without a new plan.
- `usage.usage_records(usage_id, tenant_id, user_id, assistant_id, kind CHAT|EMBEDDING_INDEX|EMBEDDING_QUERY|TEST, provider_code, model_code, input_tokens, output_tokens, tokens_reported, status SUCCESS|FAILED|REJECTED, error_code, latency_ms, estimated_cost, cost_currency, cost_known, trace_id, occurred_at)`: append-only (no UPDATE or DELETE for the app role), references only.
- `usage.usage_daily(tenant_id, day, user_id, assistant_id, model_code, kind, requests, failures, input_tokens, output_tokens, estimated_cost)`: upserted in the same transaction as the record, so reports read a small table and quota checks are one indexed lookup. No separate async job needed in V1.
- Row-level security: tenants see only their rows; platform administrators see all tenants' **aggregates** and plans (usage records hold no content, so this does not conflict with the owner-only conversation rule).

**Backend (`usage/`, `subscription/`).**
- `UsageRecorder` called after every gateway call: chat from `ChatService` (answered, failed, abstained-without-call counted as zero tokens, not a model request), embeddings from the indexer and retrieval, connection tests as TEST. Cost from the catalogue price at the time (stored on the record so later price edits do not rewrite history).
- `QuotaService.check(tenant, QuotaKey, amount)`: loads the effective limits (plan, overrides, defaults per U-03), returns ALLOW, WARN (threshold crossed) or BLOCK. Used by document upload (replacing the E-06 platform defaults), user creation and invitation, knowledge base creation, assistant creation, chat and embedding (token allowance, request rate).
- Error contract: `QUOTA_EXCEEDED` (HTTP 429 for rate, 403 or 409 for allowance per U-05) with `details` naming the limit key, never other tenants' data; `Retry-After` for rate limits.
- Endpoints: platform `GET/POST/PUT /platform/plans`, `GET/PUT /platform/tenants/{id}/subscription`, `GET /platform/usage` (aggregates); tenant `GET /subscription`, `GET /usage/summary`, `GET /usage/breakdown?by=user|assistant|model|day`. ETag and `If-Match` on plans and subscriptions.
- Audit: plan created, changed, retired; subscription assigned, changed, suspended; override set; quota block (rate-limited to avoid log flooding). Details hold ids, key names and old and new numbers only.

**UI.** Admin UI: Plans (list, edit limits, retire), tenant subscription (assign plan, overrides), Usage (per tenant, per model, period). Customer Studio: Subscription (plan, limits, current use as meters, warning banner) and Usage Analytics (by day, user, assistant, model; costs labelled as estimates). A visible but non-blocking warning appears in chat and upload when a threshold is crossed.

## 5. Decisions needed (my default first)
| # | Decision | Default | Other options |
|---|---|---|---|
| U-01 | Plans seeded | None. The platform ships with a single internal plan `DEFAULT` whose numbers are the current platform defaults (1000 documents, 5 GB, 50 assistants) and no token cap; real plans are created by a platform administrator in the screen. The illustrative Starter, Business, Enterprise prices are not seeded | Seed Starter and Business with limits you give me |
| U-02 | Prices in the plan | No price field in V1: plans hold limits only; billing is outside this epic (O-010) | Add `price`, `currency`, `billing_period` as informational fields (no payment) |
| U-03 | Tenant with no subscription | Treated as the `DEFAULT` plan. A missing limit key means unlimited | Block all model use until a plan is assigned; or treat missing keys as zero |
| U-04 | Usage period | Calendar month in UTC | Subscription anniversary; rolling 30 days |
| U-05 | When an allowance is reached | Per limit: documents, users, knowledge bases, assistants are hard blocks; token allowances warn at 80 % and 100 %, block at 100 % unless the plan sets `overage_policy = ALLOW` | Always warn only; always block |
| U-06 | Warning thresholds | 80 % and 100 % | Configurable per plan |
| U-07 | Token check timing | Before the request (blocks if already at or over the allowance), recorded after; one request can overshoot by its own size | Reserve an estimated amount before the call and settle after (more accurate, more complex) |
| U-08 | Rate limit | Per user, per minute, from the plan key `requests_per_minute_per_user`, counted in the database so it holds with several instances; default none | In-memory per instance (simpler, wrong with several instances) |
| U-09 | Who sees per-user usage | Tenant owners and administrators see counts, tokens and estimated cost per user, never content; a member sees only their own | Tenant totals only, no per-user view |
| U-10 | Suspended or closed tenant | Existing rule stays (suspended: no sign-in per earlier epics); the subscription status SUSPENDED blocks new model requests and uploads but allows read and delete | Block everything for the tenant |
| U-11 | Unknown price | Cost stored as null with `cost_known = false`; reports show "unknown" and sum only known costs, with a note | Treat as zero |
| U-12 | Retention of usage records | Keep forever in V1 (ids and numbers only); daily aggregates are permanent. A purge period is yours to give | A fixed period with a purge job |
| U-13 | New permissions | Platform: `PLATFORM_PLAN_MANAGE`, `PLATFORM_USAGE_READ`. Tenant: `TENANT_SUBSCRIPTION_READ`, `TENANT_USAGE_READ`, held by OWNER and ADMIN | Reuse existing platform and tenant admin permissions |
| U-14 | Currency | Cost in the currency of the catalogue price; totals per currency, never converted | Convert to one reporting currency with an admin-entered rate |
| U-15 | Failed and rejected requests | Failed model calls are recorded with zero or reported tokens; quota-rejected requests are recorded as REJECTED (no tokens) and not charged | Do not record rejected requests |
| U-16 | Existing tenants at upgrade | Migrated to the `DEFAULT` plan with no change in behaviour | Require an explicit plan for each |

Still open from before: F-12, C-13, C-14, and the pending approvals listed in earlier reports.

## 6. Phases
1. **Analysis** (this document) and your decisions.
2. **Database:** migrations for plans, subscriptions, usage records, daily aggregates, grants, row-level security and new permissions; SQL validation script (tenant isolation, append-only usage, one current subscription, aggregate upsert, no content columns) and a migration integration test.
3. **Backend:** recorder, quota service, plan and subscription services, endpoints, audit; unit tests (limit resolution, thresholds, cost maths, unknown price) and integration tests with a fake gateway (concurrent uploads at the limit, rate limit, spoofed tenant id, suspended subscription, tenant isolation of reports, token allowance block).
4. **Admin UI and Customer Studio:** Plans, tenant subscription, Usage (platform); Subscription and Usage Analytics (tenant); specs.
5. **Verification and documents:** API spec, completion report, limitations.

## 7. What I need from you
Approve the defaults ("approve defaults") or change any row. The ones I most want your answer on: **U-01** (do you have real plan limits to seed, or start with the single default plan), **U-05** (block or warn at the token allowance) and **U-10** (what a suspended subscription may still do).
