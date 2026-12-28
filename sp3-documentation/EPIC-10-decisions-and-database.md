# EPIC-10 Usage, quotas and subscription: decisions and database (Phase 2)

Status: Phase 2 delivered (database only). Decisions U-01 to U-16 were approved as defaults on 2026-12-28. Nothing in the application uses these tables yet; Phase 3 does.

## 1. Decisions as approved
| # | Decision | Approved |
|---|---|---|
| U-01 | Plans seeded | Only the internal `DEFAULT` plan (1000 documents, 5 GB, 50 assistants, no token cap). No Starter, Business or Enterprise plan and no price is seeded |
| U-02 | Price in the plan | None; plans hold limits only. Billing is outside this epic (O-010) |
| U-03 | Tenant with no subscription | Treated as `DEFAULT`; an absent limit key means unlimited |
| U-04 | Usage period | Calendar month, UTC |
| U-05 | Allowance reached | Documents, users, knowledge bases, assistants: hard block. Token allowances: warn at 80 % and 100 %, block at 100 % unless the plan sets `overage_policy = ALLOW` |
| U-06 | Thresholds | 80 % and 100 % |
| U-07 | Token check timing | Checked before a request, recorded after; one request can overshoot by its own size |
| U-08 | Rate limit | Per user and minute, `requests_per_minute_per_user`, counted in the database; default none |
| U-09 | Per-user usage | Owners and admins see per-user counts and cost, never content; a member sees only their own |
| U-10 | Suspended subscription | Blocks new model requests and uploads; reading and deleting stay allowed |
| U-11 | Unknown price | Cost is null with `cost_known = false`; reports show "unknown" |
| U-12 | Retention of usage data | Kept; no purge in V1 (you may give a period later) |
| U-13 | Permissions | `PLATFORM_PLAN_MANAGE`, `PLATFORM_USAGE_READ`, `TENANT_SUBSCRIPTION_READ`, `TENANT_USAGE_READ` |
| U-14 | Currency | Totals per currency, never converted |
| U-15 | Failed and rejected requests | Both recorded; rejected ones carry no tokens and no cost |
| U-16 | Existing tenants | Moved to `DEFAULT` by the migration; no change in behaviour |

## 2. What the migrations create
**V28 `subscriptions_and_usage`**
- `platform.valid_limits(jsonb)`: a limit object has lower_snake_case keys with whole numbers from 0 to 15 digits, except `overage_policy` (`BLOCK` or `ALLOW`). Which key names are known is checked by the application, so adding a limit never needs a migration.
- `platform.subscription_plans` (code immutable, `DEFAULT` can never be retired, status ACTIVE or RETIRED) with the `DEFAULT` plan.
- `platform.subscriptions` (TRIAL, ACTIVE, SUSPENDED, ENDED; at most one current per tenant by a partial unique index; ended ones are history and cannot change; `limit_overrides_json` per tenant). Every existing tenant gets a `DEFAULT` subscription; a closed tenant's is already ended.
- `usage.usage_records`: append-only (no UPDATE or DELETE right, and a trigger stops even the owner). One row per model request, rejection or test: ids, kind, provider, model, tokens, `tokens_reported`, status, error code, latency, cost estimate with `cost_known`, trace id. No content column exists. Constraints keep it consistent: unreported tokens are zero (nothing is guessed), a rejection has no tokens and no cost, an error code goes with failures and rejections only, a cost is either complete (amount and currency) or absent.
- `usage.usage_daily`: totals per UTC day, tenant, kind, user, assistant, provider, model and currency (the all-zero UUID or empty text stand for "none" so they can be in the key and be upserted). Requests, failures, rejections, tokens, requests with unreported tokens, summed known cost, requests with unknown cost, latency total.
- `usage.rate_counters`: request count per tenant, user and minute for the per-user rate limit.

**V29 `subscription_usage_permissions_grants_and_row_level_security`**
- The four permissions and their roles: platform administrator for the two platform ones; tenant owner and tenant administrator for the two tenant ones. Members and reviewers get none (their own usage needs no permission).
- A tenant can read its own subscription and the plan it points at (and `DEFAULT`), never another tenant's plan. Plans and subscriptions are written **only** in a platform-scoped transaction, so a tenant cannot change its own plan or limits even through a bug.
- Usage records and rate counters: the tenant's own context only. Platform operators read **daily totals only**, not per-request rows. Daily totals hold per-user and per-assistant ids and counts (no content), so a platform operator can see which user ids used how much; if that is not acceptable, say so and Phase 3 will aggregate it away in the platform view or the policy will be tightened.
- Rate-counter windows older than an hour can be deleted by a purge task; nothing else is ever deleted in these tables.

## 3. Checks run
- `validate_usage.sh`: 123 SQL checks against PostgreSQL 16 (as the real runtime role, with the migrations applied in two steps so the tenant backfill is exercised): limit shapes, plan and subscription rules, tenant isolation, platform-scope rules, append-only records, cost and token consistency, upserts, purge, permissions and grants. All pass. It found one real defect (a record with a cost but no currency was accepted), now fixed in V28.
- `SubscriptionUsageSchemaMigrationIT` (new): the same rules as an integration test. **Not run by me** (no Maven here); the SQL it exercises is the SQL validated above. Please run `mvn clean verify` and send me the result.

## 4. Known limitations and open points for Phase 3
- New tenants have no subscription row yet. Until Phase 3 creates one on tenant creation, the application treats a missing subscription as `DEFAULT` (U-03).
- The quota checks that must be race-free (documents, users, knowledge bases, assistants, rate limit) will take a transaction-scoped advisory lock per tenant in the application; no table is needed for that.
- pgvector is not installed in my sandbox, so the earlier vector column is replaced by an array there; V28 and V29 do not touch vectors.
