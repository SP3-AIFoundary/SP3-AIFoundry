# EPIC-03 Model / provider management: Phase 1 analysis and plan

Status: **analysis only. No code, migrations or configuration have been changed. Waiting for approval and answers (section 6).**

Sources: `FUNCTIONAL_REQUIREMENTS.md` section 3 (FR-MOD-001 to 006), `AI_RAG_DESIGN.md` section 10, `DATABASE.md` (`ai_model`), `API_AND_DEPENDENCIES.md`,
`SECURITY_AND_GOVERNANCE.md`, `ARCHITECTURE.md`, `MODULE_INDEX.md`, `KNOWN_ISSUES.md` (O-006), `PROJECT_CONTEXT.md` (initial providers OpenAI and Gemini),
`UI_SCREEN_SPECIFICATIONS.md` (Model Providers, Model Catalogue), and the completed EPIC-01 and EPIC-02 code.

The documents give no scope list or acceptance criteria for EPIC-03 beyond the six requirements and the table starter. Section 1 is derived from them; please confirm.

## 1. Requirements

| ID | Requirement | Source |
|---|---|---|
| R-01 | Platform administrators configure approved AI providers and models | FR-MOD-001 |
| R-02 | A provider-neutral model interface for product modules (chat, embeddings, streaming, token usage, model metadata, errors and rate limits; capability flags per model) | FR-MOD-002, AI_RAG s10 |
| R-03 | Tenant model access is controlled by platform policy and subscription | FR-MOD-003 |
| R-04 | Provider credentials resolved from a secrets manager at runtime; never in the database, logs, browser traffic or Angular | FR-MOD-004, Security, BR-009 |
| R-05 | Every model request records provider, model, latency, token usage where available, status, estimated cost | FR-MOD-005 |
| R-06 | Provider timeout, rate-limit and error handling | FR-MOD-006 |
| R-07 | Provider-specific request and response types stay inside adapters | API_AND_DEPENDENCIES |
| R-08 | Initial providers OpenAI and Gemini; extensible | PROJECT_CONTEXT |
| R-09 | Platform-admin screens: Model Providers (status and secret reference), Model Catalogue (capabilities, availability) | UI spec |
| R-10 | Starter data model `ai_model`: `model_providers`, `model_catalog`, `tenant_model_configs`, `provider_secret_refs` | DATABASE.md |
| R-11 | Starter API: `GET /models`, `GET /model-profiles` (illustrative only) | API_AND_DEPENDENCIES |

Out of scope per the documents: assistant configuration and model profiles (EPIC-08), embedding pipelines (EPIC-06), chat (EPIC-09), usage aggregation, quotas and
subscription plans (EPIC-10), audit viewer (EPIC-11), GCP provisioning (EPIC-12).

## 2. What earlier epics provide

| Item | Effect on EPIC-03 |
|---|---|
| EPIC-02 permissions come from `identity.permissions` (seeded by migration) and are granted to system roles | New permissions are new migration rows and need your approval (B-06) |
| `AuditRecorder`, standard error contract, ETag and `If-Match` concurrency (EPIC-01) | Reused for provider and policy changes |
| Row-level security pattern with `sp3.tenant_id`, `sp3.platform_scope` (EPIC-02 V10) | Applies to `tenant_model_configs` |
| Angular guards, `permissionGuard`, state components | Reused for the new platform screens |
| No GCP, no Secret Manager and no provider API keys in the authoring sandbox | Live calls and Secret Manager cannot be tested here; see B-02 and B-03 |

## 3. Proposed design (nothing built)

**Where it lives:** an `aimodel` package inside Platform Core (`ai_model` schema), with a provider-neutral port (`ModelGateway`) and one adapter per provider behind it.
Product modules depend only on the port (R-02, R-07).

**Secrets:** the database stores only a secret **reference** (resource name), never a key. A `SecretResolver` port returns the value at call time, never cached to disk, never logged.
Adapters: environment-variable resolver for local development, Google Secret Manager resolver for deployment (B-02).

**Policy:** a tenant may use a model only if the platform administrator has enabled it for that tenant and purpose (chat or embedding). Subscription-based gating is added by EPIC-10.

### Proposed data model (Phase 2, pending decisions)

| Table | Key points |
|---|---|
| `ai_model.model_providers` | `code` (OPENAI, GEMINI), `name`, `status` ACTIVE / DISABLED, timeout and retry settings, audit columns, `version` |
| `ai_model.model_catalog` | provider, `model_code`, `display_name`, `purposes` (CHAT, EMBEDDING), capability flags (streaming, structured output, context window, embedding dimensions), `status`, optional price per million tokens entered by the administrator, `version` |
| `ai_model.tenant_model_configs` | tenant, model, purpose, `enabled`, `config_json` (validated, no secrets); row-level security like EPIC-02 |
| `ai_model.provider_secret_refs` | provider, nullable tenant (platform-wide when null), `secret_resource_name`, no value; unique per scope |
| Permissions and grants | New rows in `identity.permissions` and role grants (B-06) |

### Proposed API (illustrative until approved; `/api/v1`, standard errors)

| Endpoint | Purpose |
|---|---|
| `GET/POST /platform/model-providers`, `GET/PATCH /platform/model-providers/{id}` | Provider registry (ETag, If-Match) |
| `PUT /platform/model-providers/{id}/secret-ref` | Set the secret reference; response never contains a value |
| `POST /platform/model-providers/{id}/test` | Resolve the secret and make one minimal call; reports success or failure category only (B-11) |
| `GET/POST /platform/models`, `PATCH /platform/models/{id}` | Catalogue |
| `GET/PUT /tenants/{id}/model-access` | Platform admin enables models per tenant and purpose |
| `GET /models` | For tenant users: models enabled for their own tenant (tenant from the token) |

### Gateway behaviour (R-06)

Per-provider connect and read timeouts, bounded retries only for idempotent and safe failures (429, 5xx, timeouts) with backoff and jitter, circuit breaker, a normalised error
model (rate limited, timeout, provider error, invalid request, unauthorised) without raw provider bodies, and usage metadata (tokens, latency, status) returned on every call.

### Angular (sp3-admin-ui)

Model Providers screen (list, create, enable or disable, secret reference field with explanatory text, test connection), Model Catalogue screen, and a "Model access" section on the tenant page.
All states (loading, empty, error, forbidden), guards and tests as in EPIC-01 and EPIC-02.

## 4. Dependencies

- EPIC-02: done. EPIC-10 owns usage aggregation, quotas and subscription; EPIC-08, 09, 06, 07 consume the gateway.
- Secret Manager and provider accounts are external; the user has to supply API keys for any live test.
- Provider terms, pricing, data residency and retention must be validated by the owner before a provider is approved (Security s5): not decidable by the platform.

## 5. Risks

1. Provider API keys are high-value secrets: any leak (log, error body, test endpoint, Angular) is critical. Tests must assert they never appear in responses, logs or audit details.
2. Live provider behaviour cannot be verified in the authoring environment. Adapters can be verified against recorded-format fixtures and fakes; **a fake must never be presented as the real provider**.
3. The "test connection" call costs money and sends data to a third party.
4. Embedding dimension changes break existing vector indexes (EPIC-06): a catalogue entry's dimension must be immutable once used.
5. Estimated cost depends on prices that change; stored prices can be stale (R-05 says "estimated").
6. New libraries (HTTP clients, Resilience4j, Secret Manager client): versions will be verified first.

## 6. Open decisions (recommended option first)

| ID | Decision | Options | Recommendation |
|---|---|---|---|
| B-01 | Gateway (O-006) | (1) Own thin gateway inside Platform Core; (2) third-party gateway; (3) separate AI Gateway service now | (1): fewest deployables, fits the module index, adapters stay replaceable |
| B-02 | Secrets | (a) Reference only; env-var resolver locally and Secret Manager resolver behind the same port; (b) store encrypted keys in the database | (a). The Secret Manager resolver is written but only testable once GCP exists |
| B-03 | Scope of this epic and adapters | (1) Registry, policy, secret refs, gateway port and OpenAI and Gemini adapters (chat and embeddings); (2) registry and policy first, adapters as a second slice when you have provider keys | (2): the first slice is fully testable here; adapters need your keys to be verified live |
| B-04 | Key scope | Platform-wide keys only now, or per-tenant keys (the starter table allows a tenant) | Platform-wide now; the table keeps the nullable tenant column for later |
| B-05 | Tenant access policy | Explicit allow-list per tenant and purpose set by the platform administrator; default no models | As stated; subscription rules arrive with EPIC-10 |
| B-06 | Permissions (role matrix addition) | `PLATFORM_MODEL_READ`, `PLATFORM_MODEL_MANAGE`, `PLATFORM_TENANT_MODEL_MANAGE` for the platform administrator; `TENANT_MODEL_READ` for owner and administrator | As stated; members and reviewers none yet |
| B-07 | Usage records (R-05) | (a) Gateway returns usage metadata, and the `ai_usage_records` table plus persistence are built in EPIC-10; (b) create the table now | (a): avoids touching EPIC-10's tables; this epic proves the metadata is returned |
| B-08 | Catalogue content | Administrators enter models and capabilities by hand; no seeded models, no invented prices | As stated |
| B-09 | Resilience defaults | Timeouts, retries and breaker thresholds as per-provider settings with conservative defaults proposed in Phase 2 | Confirm |
| B-10 | Provider approval | An administrator-recorded approval (who and when) before a provider can be ACTIVE, covering terms, residency and retention | Include a simple approval record; the legal review itself is yours |
| B-11 | "Test connection" | Include (one minimal call, outcome category only) or omit | Include, with a confirmation in the UI because it sends a request and may cost money |
| B-12 | Model streaming | Part of the port now (capability flag) or later with EPIC-09 | Port and flag now, streaming implemented with the adapters |

## 7. Implementation plan (starts only after approval)

| Phase | Work | Output |
|---|---|---|
| 2 Database | Migrations V11 onward: `ai_model` tables, permissions and grants, runtime grants, RLS for tenant configs; validated on PostgreSQL 16 | SQL, notes, evidence |
| 3 Backend | Registry and policy APIs, secret reference handling, `SecretResolver` and `ModelGateway` ports, resilience, audit events, tests; adapters per B-03 | Source, tests |
| 4 Angular | Providers, Catalogue, tenant model access, tests | Source, tests |
| 5 Verification | `mvn verify`, `npm test` and build, leak tests (no secret in responses, logs, audit), cross-tenant tests; completion report | Evidence and report |

Delivered as patches against your current tree, without touching `application*.properties` unless a setting must change (I will flag it first).

## 8. Planned test coverage (indicative)

- Registry: create, update, disable, concurrent edit (ETag), validation, duplicate codes, closed or disabled provider effects on tenant access.
- Secrets: the secret value never appears in any response, log line, audit entry or exception; resolver failure fails closed.
- Policy: tenant sees only its own enabled models; another tenant's configuration is unreachable by ID guessing; a model not enabled is refused by the gateway.
- Gateway: timeout, 429 with backoff, 5xx retry limit, breaker opening, normalised errors, usage metadata present.
- Permissions: every endpoint without a token (401) and without the permission (403).
- Audit entries for every change, without secrets.
