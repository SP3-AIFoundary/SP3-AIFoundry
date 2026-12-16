# EPIC-03 Phase 2: decisions in force and database design

Status: migrations V11 to V13 written and validated on PostgreSQL 16 with 72 SQL-level checks (all passed, run against the real non-owner runtime role). The Java test
`AiModelSchemaMigrationIT` is written but **not yet run** (the authoring environment cannot run Maven): run `mvn clean verify`.

## 1. Decisions treated as approved

You asked to continue after the analysis, so B-01 to B-12 are in force **as recommended** in `EPIC-03-analysis-and-plan.md` section 6. Tell me if any should change; B-06 (permissions)
and B-09 (resilience numbers) are the ones that are cheapest to change now.

| ID | In force |
|---|---|
| B-01 | Own thin gateway inside Platform Core |
| B-02 | Secret references only; local resolver reads an environment variable, Secret Manager resolver behind the same port |
| B-03 | First slice: registry, policy, secret references, gateway port, Angular screens. OpenAI and Gemini adapters are a second slice, when you have provider keys |
| B-04 | Platform-wide keys only (`tenant_id` must be NULL for now) |
| B-05 | Explicit allow-list per tenant and purpose; no row means no access |
| B-06 | `PLATFORM_MODEL_READ`, `PLATFORM_MODEL_MANAGE`, `PLATFORM_TENANT_MODEL_MANAGE` to the platform administrator; `TENANT_MODEL_READ` to tenant owner and tenant administrator |
| B-07 | Usage metadata returned by the gateway; the usage table is EPIC-10's |
| B-08 | Nothing seeded: no providers, models or prices |
| B-09 | Resilience settings per provider (defaults below) |
| B-10 | A provider becomes ACTIVE only with a recorded approval (who, when, note) |
| B-11 | "Test connection" included, with a confirmation in the UI |
| B-12 | Streaming is a capability flag and a port feature now; implemented with the adapters |

## 2. Tables (schema `ai_model`)

| Table | Purpose | Notable rules |
|---|---|---|
| `model_providers` | Approved providers | Code `^[A-Z][A-Z0-9_]{1,29}$`, immutable; status ACTIVE or DISABLED (default DISABLED); ACTIVE requires `approved_by`; `approved_by` and `approved_at` set together; resilience ranges: connect timeout 100 to 60000 ms (default 5000), read timeout 1000 to 300000 ms (default 60000), retries 0 to 5 (default 2), breaker failure rate 1 to 100 % (default 50), breaker open 1 to 600 s (default 30) |
| `model_catalog` | Models | Unique per provider and model code; at least one purpose; embedding size required exactly for embedding models (1 to 16000); streaming and structured output need chat; prices optional, non-negative, with currency and "as of" date together; provider, model code, embedding flag and embedding size are **immutable** (create a new entry instead) |
| `provider_secret_refs` | Where the credential lives | Only a **name** in one of two formats is accepted: `projects/<id or number>/secrets/<name>[/versions/<n or latest>]` or `env:<UPPER_CASE>`. A pasted API key fails the check. One platform-wide reference per provider; tenant-specific references refused for now |
| `tenant_model_configs` | Tenant allow-list | Unique per tenant, model and purpose; purpose CHAT or EMBEDDING and the model must support it (trigger); `config_json` must be an object up to 8 KB (the service will allow only known non-secret keys) |

All four have audit actors (real users), `created_at`, `updated_at` (trigger) and `version` for optimistic locking. Nothing is ever deleted.

## 3. Privileges and row-level security (V13)

- The runtime role can SELECT, INSERT and UPDATE these tables, never DELETE or TRUNCATE.
- Providers, catalogue and secret references are readable in any request context (the gateway needs them while serving a tenant request) and writable **only inside a platform-scoped transaction**
  (`sp3.platform_scope = 'on'`, the same mechanism as EPIC-02). Tenant model access is readable by the owning tenant or the platform, writable only by the platform.
- **Consequence for Phase 3:** every service method that writes these tables must run in a transaction that sets the platform scope, after authorising the caller. A missed scope shows up as a
  "row-level security" error, not as silently wrong data.

## 4. Permissions (V12)

New: `PLATFORM_MODEL_READ`, `PLATFORM_MODEL_MANAGE`, `PLATFORM_TENANT_MODEL_MANAGE`, `TENANT_MODEL_READ`.
After V12: 12 permissions; platform administrator 8, tenant owner 4, tenant administrator 4, member and reviewer none.

## 5. Differences from the starter DDL (`DATABASE.md`)

- `model_catalog.capabilities_json` is replaced by typed capability and price columns, so the database can enforce every rule.
- Approval record and resilience settings added to `model_providers`; `status` has two values.
- `provider_secret_refs` reference format is enforced; `tenant_model_configs` gained actors, version and constraints.

## 6. Existing code touched (one explained change)

`IdentitySchemaMigrationIT.seededRolesAndPermissions` asserted the EPIC-02 counts (8 permissions, platform administrator 5, owner 3, administrator 3). V12 adds permissions, so the numbers are now
12, 8, 4 and 4. No other EPIC-01 or EPIC-02 file changed. No application configuration changed.

## 7. Evidence

| Check | Result |
|---|---|
| V1 to V13 applied in order on PostgreSQL 16 (placeholder replaced by the runtime role name) | All applied |
| 72 SQL-level checks as `sp3_migrator` and as the runtime role | 72 passed, 0 failed |
| Defect found by these checks | The embedding-size rule accepted a missing size because a CHECK passes on NULL; fixed in V11 before delivery |
| `AiModelSchemaMigrationIT` (7 tests) and the updated `IdentitySchemaMigrationIT` | Not run here: please run `mvn clean verify` |

## 8. Open points for Phase 3 (no new decision needed unless you object)

1. The `env:` reference is accepted by the database but the service will refuse it unless the `local` profile is active, so an environment-variable reference cannot reach a shared environment.
2. The resilience defaults above are a conservative proposal; change them freely at any time through the API.
3. A model's embedding size cannot be edited. If a provider changes it, add a new catalogue entry and disable the old one.
