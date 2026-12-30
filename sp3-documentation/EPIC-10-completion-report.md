# EPIC-10 completion report: usage, quotas and subscription

Status: **database, backend, Admin UI and Customer Studio verified by your runs (`mvn clean verify`, `npm test`, `npm run build` reported "All green" after phases 2, 3 and 4).** No real provider has reported tokens through this path, so real token counts and costs are unverified (section 2). I did not record test counts: your pasted failing backend run showed 230 integration tests, and the passing re-run's totals were not sent to me.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| R-01 Model access controlled by platform policy and subscription (FR-MOD-003) | Platform policy was already done (EPIC-03). Subscription side: a suspended subscription blocks every model request. **No per-plan list of allowed models** (see 4.1). | `QuotaService`, `ApiIT.suspended` |
| R-02 Each model request records provider, model, latency, tokens, status, estimated cost (FR-MOD-005, FR-USG-001) | Done for chat, indexing and question embedding; failed and refused requests recorded too | `UsageRecorder`, `CostEstimator`, `usage.usage_records` |
| R-03 Upload validates the quota (FR-DOC-002) | Done: document count and stored bytes, plus suspension | `DocumentService.checkQuota` |
| R-04 Usage by tenant, user, assistant, model, period (FR-USG-002) | Done (tenant sees day, person, assistant, model, kind; platform sees tenant, model, day, kind) | `UsageService`, both UIs |
| R-05 Quotas and rate limits enforced; warn or block by plan policy (FR-USG-003) | Done: hard blocks for users, knowledge bases, assistants, documents, storage; token allowances warn from 80 %, block at 100 % unless `overage_policy = ALLOW`; per-user per-minute rate limit | `QuotaService`, `SubscriptionUsageApiIT` |
| R-06 Platform administrators define plans (FR-SUB-001) | Done | `PlanService`, Admin UI Plans |
| R-07 Tenants see plan and usage (FR-SUB-002) | Done | Customer Studio Plan and Usage |
| Security test: quota and rate-limit bypass attempts are rejected | Covered by integration tests: race at the limit (4 parallel creations, 1 succeeds), tenant isolation, member and platform access rules | `SubscriptionUsageApiIT` |

## 2. Evidence
- **Database (V28, V29):** 123 SQL checks passed on PostgreSQL 16 in my sandbox (found and fixed one real defect); `SubscriptionUsageSchemaMigrationIT` ran green on your machine. One run failed on hard-coded permission counts in `IdentitySchemaMigrationIT`; fixed.
- **Backend:** `mvn clean verify` green on your machine after three rounds of fixes that your runs found: a test compile error (`isSorted` on a key set), an unaccepted explicit `by=tenant` / `by=day` on the usage reports, and chat questions not checking the embedding allowance. New tests: `SubscriptionUsageApiIT` (plans, retiring, subscriptions, user seats, resource limits, race at the limit, usage recorded, failures recorded, token allowance, rate limit, suspension, isolation), `LimitRulesTest`, `PlanServiceRulesTest`, `CostEstimatorTest`.
- **Admin UI and Customer Studio:** `npm test` and `npm run build` green. Specs: API clients, limit parsing, plans page, tenant plan panel, usage pages, banner and its service, error wording.
- **Not tested anywhere:**
  - Token counts and costs from any real provider (tests use a fake gateway reporting fixed tokens). Providers that report no usage show as "tokens not reported" and "cost unknown".
  - The screens in a browser against a running service; screen reader use; load and speed (the advisory lock serialises quota-checked changes per tenant); an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V28__subscriptions_and_usage.sql`, `V29__subscription_usage_permissions_grants_and_row_level_security.sql` |
| Backend | `subscription/` and `usage/` (new); hooks in `DocumentService`, `DocumentIndexer`, `AssistantService`, `KnowledgeBaseService`, `TenantUserService`, `RetrievalService`, `AssistantPlaygroundService`, `ChatService`; `ApiException` and `GlobalExceptionHandler` (429 and `Retry-After`) |
| Admin UI | `features/subscription/*`, tenant page, `app.routes.ts`, `app.html`, `styles.css` |
| Customer Studio | `features/subscription/*`, `core/api/quota-problem.ts`, the wording files of chat, documents, knowledge bases and assistants, `app.*`, `styles.css` |
| Tests | see section 2 |
| API spec | `EPIC-10-api-spec.md` |
| Other docs | `EPIC-10-analysis-and-plan.md`, `EPIC-10-decisions-and-database.md`, `EPIC-10-backend-notes.md`, `EPIC-10-admin-and-studio-ui.md` |
| Patches (in order) | `phase1-analysis`, `phase2-database`, `phase2-permission-count-fix`, `phase3-backend`, `phase3-compile-fix`, `phase3-test-fixes`, `phase4-admin-ui`, `phase4-studio-ui`, `phase5-docs` |

## 4. Known limitations
1. **No per-plan model allow-list.** A plan limits quantities, not which models a tenant may use; that stays a platform choice per tenant (EPIC-03 model access).
2. **Token allowances can be passed by one request.** They are checked before and recorded after (U-07).
3. **New tenants have no subscription row** until an operator assigns a plan; they run on DEFAULT (1000 documents, 5 GB, 50 assistants, no token cap).
4. **The platform ceilings stay as a safety net.** The smaller of plan and ceiling applies, so raising a plan above a ceiling has no effect until the ceiling is raised.
5. **Connection tests are not recorded** (they belong to no tenant).
6. **Blocked resource creations are not audited** (uploads, users, knowledge bases, assistants); refused model requests are `REJECTED` usage rows. A retry's refusal carries no assistant id.
7. **A failed usage write is only logged** (no content, no counter); the answer is not lost.
8. **No billing, prices for plans, invoices or currency conversion** (U-02, U-14). Costs are estimates from catalogue prices of the moment.
9. **No retention or purge of usage records** (U-12). Records and daily totals grow without limit; a purge job needs a decision.
10. **Rate limit** is per person and minute, kept in the database; it is not a protection against floods (a reverse proxy is still needed).
11. Per-user usage is visible to tenant owners and administrators (counts and estimated cost only).
12. The Studio has no screen for inviting people, so the user-limit message there is the server's own text.

## 5. Decisions
U-01..U-16 were approved ("approve defaults", 2026-12-28). Added without a prior question, for you to confirm or change:
- Platform ceilings remain (4.4); a chat question also counts against the embedding allowance; a retry is admitted without an assistant id; connection tests are not recorded; no subscription row for new tenants.
- Still open from earlier epics (unchanged): **F-12**, **C-13**, **C-14**, example questions for the minimum match, the EPIC-03 Test-button patch, and the NVIDIA indexing problem.

## 6. Setup
- No new software. Flyway applies V28 and V29 on start; existing tenants are moved to DEFAULT by V28.
- No new required settings. Existing ceilings: `sp3.documents.max-documents-per-tenant`, `sp3.documents.max-bytes-per-tenant`, `sp3.assistants.max-per-tenant`.
- To try it: sign in to the Admin UI as a platform administrator; **Plans** shows DEFAULT; create a plan; open a tenant, **Plan and limits**, assign it with, for example, `monthly_input_tokens = 100`. In Customer Studio as that tenant's owner, open **Plan** to see the meters, ask questions in **Chat** until the banner appears, and see **Usage**.
- Roles: platform administrators get the plan and usage permissions; tenant owners and administrators get the subscription and usage read permissions through V29. Existing sessions pick them up at the next sign-in.
