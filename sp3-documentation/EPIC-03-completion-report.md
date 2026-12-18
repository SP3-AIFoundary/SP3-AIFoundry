# EPIC-03 completion report: model and provider management

Date: 2026-12-17. Status: **first slice complete; adapters slice open** (see section 4).

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| FR-MOD-001 approved providers | Done (registry, approval record, activation rules) | V11-V13, `ModelAdminController`, Providers screen |
| FR-MOD-002 gateway with timeouts, retries, circuit breaker, normalised errors | **Core done, no provider adapter yet** | `aimodel.gateway`; nothing calls a real provider |
| FR-MOD-003 model catalogue and capabilities | Done | Catalogue API and screen |
| FR-MOD-004 estimated prices | Done (admin-entered estimates) | price endpoint, Catalogue screen |
| FR-MOD-005 per-tenant model policy | Done (explicit allow-list per tenant and purpose) | model-access API, tenant "Model access" section |
| FR-MOD-006 secrets handled safely | Partly: references only, format enforced, `env:` local only. **Secret Manager resolver not built** | `SecretReferencePolicy`, `EnvSecretResolver` |

## 2. Evidence
- `mvn clean verify`, `npm test` and `npm run build`: all succeeded on your machine after each patch (reported 2026-12-16 and 2026-12-17). You did not send the test counts, so none are quoted here.
- Tests written: `AiModelSchemaMigrationIT`; `ModelRegistryApiIT` (9, includes permission matrix, tenant isolation and secret handling); gateway unit tests `CircuitBreakerTest` (4), `DefaultModelGatewayTest` (9), `EnvSecretResolverTest` (3); front end 33 across 4 spec files.
- Before delivery I also ran 72 SQL checks of the migrations on PostgreSQL 16 (all passed) and ran the gateway's retry and breaker logic once with a failing stub.
- Not tested anywhere: any call to a real provider, Secret Manager, the browser against a running server (no end-to-end run), load or concurrency, and an independent security review.

## 3. Deliverables
Patches: `EPIC03-phase1-analysis`, `phase2-database`, `phase3a-backend-registry`, `phase3b-gateway-core`, `phase4-admin-ui-models`, and this docs patch.
Docs: `EPIC-03-analysis-and-plan.md`, `EPIC-03-decisions-and-database.md`, `EPIC-03-backend-registry.md`, `EPIC-03-gateway.md`, `EPIC-03-admin-ui-models.md`, `EPIC-03-api-spec.md`, this report.
Source: migrations V11-V13; package `aimodel` (9 classes) and `aimodel.gateway` (15 classes) in the service; `features/models` in the admin UI (3 screens, API client, text and fixtures, 4 specs); small edits to `app.routes.ts`, `app.html`, `tenant-detail.page.*`.

## 4. Known limitations
1. No OpenAI or Gemini adapter, so no model call can happen yet. Needs your provider keys.
2. No Google Secret Manager resolver (needs a Maven dependency you must approve). A `projects/...` reference gives `SECRET_UNAVAILABLE`.
3. No "test connection" endpoint or button (needs 1).
4. No code builds a gateway target from a tenant's enabled model (needs 1).
5. Circuit-breaker state is per application instance.
6. Keys are platform-wide only (B-04); per-tenant keys need a later migration.
7. Usage and cost are not stored (EPIC-10). Prices are estimates.
8. The screens cannot edit a model's name, limits or notes, and show the approver as an ID only.
9. Streaming and embeddings are modelled as capabilities only; no gateway method for them yet.
10. Tenant `config_json` is not exposed.

## 5. Decisions
Confirmed 2026-12-16: B-06 (permissions), B-09 (5 s connect, 60 s read, 2 retries, breaker 50% and 30 s), A-19 to A-22. B-01 to B-05, B-07, B-08, B-10 to B-12 are in force as recommended.
Open: whether tenant members should see the model list; whether tenant admins may hide a model; per-tenant keys (B-04); retention of provider approvals.

## 6. Setup
No new configuration. Apply the patches in order, run `mvn clean verify`, then `npm test` and `npm run build`. To try the registry locally use the `local` profile and a reference such as `env:SP3_DEMO_KEY`; no key is stored anywhere in the repository.

## 7. Still outstanding from earlier
Rotate the database password that was in `application.properties` history; independent review of the authentication code before production.
