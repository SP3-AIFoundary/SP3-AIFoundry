# EPIC-01 Tenant Onboarding and Lifecycle: completion report

Status: **EPIC-01 complete on its own scope: backend integration tests (41/41), unit tests (18/18 and 61/61) and the production UI build all pass on the developer's machine. Not end-to-end runnable until EPIC-02 provides sign-in.**
Not production-ready (see section 7).

## 1. Evidence

| Item | Result | Source |
|---|---|---|
| Database migrations V1 to V5 on PostgreSQL 16 | 52 SQL-level checks passed | Run in the authoring sandbox (PostgreSQL 16.15) |
| Backend unit tests | 18 run, 0 failures (`TenantListQueryTest` 9, `TenantStatusPolicyTest` 9) | Developer's `mvn verify` output |
| `TenantSchemaMigrationIT` | 13 run, 0 failures | Developer's `mvn verify` output |
| Integration tests (`TenantSchemaMigrationIT` + `TenantApiIT`) | **41 run, 0 failures, 0 errors, 0 skipped; BUILD SUCCESS** (failsafe 3.5.4, 2026-12-12 09:57 IST). The first run had 2 failures (defects below), fixed by the fix patch. | Developer's `mvn clean verify` output |
| Angular unit tests | 61 passed in 7 files | Developer's `npm test` output |
| `npm run build` (production build) | Succeeded. Initial bundle 278.15 kB raw (76.93 kB transferred); tenant pages are lazy-loaded chunks | Developer's output |
| Real browser check, end-to-end against the API, accessibility audit | **Not done** | Blocked by EPIC-02 (no sign-in) |
| OpenAPI export, load test, failure test, penetration or dependency scan | **Not done** | |

### Defects found by verification (and fixed)

| # | Defect | Found by | Fix |
|---|---|---|---|
| 1 | `sort=slug,asc` was split at the comma into two values, so every sorted list request, including the UI's own column sort, returned 400 | `TenantApiIT.listSearchFilterPaginate` | `TenantController` reads raw `sort` values |
| 2 | Audit-rollback test used a Mockito spy that called the transactional method outside a transaction | `TenantApiIT.statusChangeRollsBackWhenAuditFails` | Test now injects a real failure with a temporary database trigger |
| 3 | Tests could not run without Docker | Developer's first `mvn verify` | `TestDatabase` falls back to `SP3_TEST_PG_*` (an external PostgreSQL) |
| 4 | Startup failures against the wrong database (`SP3TravelConnect`) | Developer's start log | Environment problem, not a code defect; see section 6 |

## 2. Requirement-to-implementation mapping

| Requirement | Implementation | Verifying tests |
|---|---|---|
| Create a tenant (name, slug, owner e-mail) | `POST /api/v1/tenants`; `TenantService.create`; `V2` | `TenantApiIT` create tests (201, duplicate 409, validation, reserved slug, mass assignment, malformed JSON) |
| Lifecycle PENDING / ACTIVE / SUSPENDED / CLOSED | `TenantStatus`, `PATCH /{id}/status` | `TenantApiIT` lifecycle tests; `TenantStatusPolicyTest` |
| Invalid transitions blocked | `TenantStatusPolicy` plus the `V2` database trigger | Exhaustive policy test; migration IT; API IT |
| A closed tenant is never reactivated | Terminal state in policy and trigger; update also rejected on closed tenants | `TenantApiIT` (409 `TENANT_CLOSED`); migration IT |
| Audit lifecycle changes | `AuditRecorder` in the business transaction; append-only `governance.audit_logs` (`V4`) | `TenantApiIT` audit assertions; atomicity test; append-only migration tests |
| List, search, filter, paginate | `GET /api/v1/tenants` (page, size, sort, status, q, createdFrom, createdTo); trigram indexes | `TenantApiIT` list tests; `TenantListQueryTest` |
| Platform-admin authorisation | Method security: `PLATFORM_TENANT_MANAGE` (write) and `PLATFORM_TENANT_READ` (read) | `TenantApiIT` 401/403/read-only tests |
| Get one tenant | `GET /api/v1/tenants/{id}` with `ETag` | `TenantApiIT` get test |
| Concurrent edits | `@Version`, `ETag` and `If-Match`: 428 when missing, 409 when stale | `TenantApiIT` concurrency test |
| Edit tenant details (D-06 addition) | `PATCH /api/v1/tenants/{id}`; slug immutable | `TenantApiIT` update tests |
| Angular list, create, detail, status | `sp3-admin-ui/src/app/features/tenants/*` | 61 Vitest tests |
| No hardcoded secrets, none in logs | Environment variables only; `.env.example` is empty; actuator and errors reveal nothing | `TenantApiIT` leak and actuator tests |

Deliberately **not** implemented (by decision): tenant self-view (D-09, EPIC-02); settings API (D-05); owner invitation and plan
assignment (EPIC-02/EPIC-10; `TenantCreated` is published with no consumer); row-level security (D-08).

## 3. API summary

| Method and path | Permission | Success | Notable errors |
|---|---|---|---|
| `POST /api/v1/tenants` | MANAGE | 201 + `ETag` | 400, 401, 403, 409 `TENANT_SLUG_CONFLICT` |
| `GET /api/v1/tenants` | READ or MANAGE | 200 page | 400 on bad paging, sort, status or dates |
| `GET /api/v1/tenants/{id}` | READ or MANAGE | 200 + `ETag` | 404 `TENANT_NOT_FOUND` |
| `PATCH /api/v1/tenants/{id}` | MANAGE | 200 | 409 `TENANT_CLOSED`, `TENANT_VERSION_CONFLICT`; 428 |
| `PATCH /api/v1/tenants/{id}/status` | MANAGE | 200 | 409 invalid transition, closed, stale version; 428 |

Error body: `{code, message, traceId, details[]}`. Full detail: `EPIC-01-backend-api.md`. Swagger UI is on only under the
`local` profile; no static OpenAPI export has been generated yet.

## 4. Files created

Everything is new in this epic. Counts by area:

| Area | Files |
|---|---|
| `sp3-platform-service` main Java | 33 (`common`, `config`, `governance`, `security`, `tenant`, `tenant/dto`) |
| `sp3-platform-service` resources | `application.properties`, `application-local.properties`, `V1` to `V5` migrations |
| `sp3-platform-service` tests | `TenantStatusPolicyTest`, `TenantListQueryTest`, `TenantSchemaMigrationIT`, `TenantApiIT`, `TestDatabase`, `docker-java.properties` |
| `sp3-admin-ui` | 42 files: config, `core`, `shared`, `features/tenants`, `testing`, 7 specs |
| `sp3-deployment/local` | `docker-compose.yml`, `.env.example`, `initdb/00-roles.sh`, `native-postgres-setup.sql` |
| `sp3-documentation` | `EPIC-01-decisions-and-database.md`, `EPIC-01-backend-api.md`, `EPIC-01-admin-ui.md`, `EPIC-01-setup.md`, this report |
| Root | `README.md`, `.gitignore` |

No file outside these four folders was changed, and no other epic was touched.

## 5. Setup

See `EPIC-01-setup.md` (tests with Docker or an external PostgreSQL, `npm` commands, database roles, `local` profile run).

## 6. Local environment issues seen (not code defects)

- The service had connected to `SP3TravelConnect` because of a stale `SP3_DB_URL` or `SP3_FLYWAY_URL` override. The developer later reported that this database no longer exists, so no cleanup is needed. The service now targets `SP3AIFoundry`.
- The roles `sp3_migrator` and `sp3_app` must exist before V5 runs (`native-postgres-setup.sql`).
- Docker Desktop 29 and later rejects the API version Testcontainers 1.21.x uses; `docker-java.properties` pins `api.version=1.44`.
  Whether this alone fixes it was not confirmed (the developer used an external PostgreSQL for tests).

## 7. Known limitations and risks

1. **No sign-in until EPIC-02.** Every `/api/v1` call returns 401 by design; the UI shows "Sign-in required". Tests simulate authentication.
2. Permission names (`PLATFORM_TENANT_MANAGE`, `PLATFORM_TENANT_READ`) are assumed and must be reconciled with EPIC-02.
3. The JWT `sub` must be a UUID, otherwise 403. Confirm against the identity provider's claims.
4. Creator and updater are user IDs with no foreign key to a users table yet.
5. `TenantCreated` has no consumer: no owner invitation or plan assignment.
6. Shared-schema tenancy is for development; the production topology is undecided (O-001).
7. Library versions (Spring Boot 3.5.7, springdoc 2.8.9, Angular 21, Vitest 4) were not pre-verified; they resolved, built and ran on the developer's machine.
8. No load, failure, security-scan or accessibility testing. Not claimed production-ready.

## 8. Open decisions (owner chose "use default")

The owner answered "use default" for all of these, so the defaults below stand. They remain business or architecture
confirmations that other epics rely on, so they stay listed.

| # | Decision | Default now in force |
|---|---|---|
| 1 | Audit **rejected** status changes (an addition by the implementer) | Yes, in an independent transaction |
| 2 | Permission names, to be reconciled with EPIC-02 | `PLATFORM_TENANT_MANAGE` / `PLATFORM_TENANT_READ` |
| 3 | Slug and reason rules and reserved words (D-10) | `a-z0-9-`, 3 to 63 chars; reason required for SUSPENDED and CLOSED |
| 4 | `PATCH /tenants/{id}` (D-06) | Kept |
| 5 | Production tenancy topology (O-001) | Undecided; shared schema for development only |
| 6 | Cloud SQL version support (D-13) | PostgreSQL 16 assumed |

## 9. Hand-off to EPIC-02

1. Sign-in and real permissions (reconcile names; confirm the JWT `sub` is a user UUID).
2. FKs from `created_by` / `updated_by` to the users table.
3. Consumer for `TenantCreated` (owner invitation); automatic PENDING to ACTIVE on owner activation (D-02).
4. Then an end-to-end browser and accessibility check of the UI, and an exported OpenAPI file.
