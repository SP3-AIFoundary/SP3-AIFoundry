# EPIC-01 Tenant Onboarding and Lifecycle: decisions and database notes

Status: Phase 2 (database) complete. Backend, Angular and verification phases are pending.

## 1. Approved decisions (approved with recommended defaults)

| ID | Decision | Resolution |
|---|---|---|
| D-01 | Authentication during EPIC-01 | Deny-all default; no temporary authentication. Tests inject authorities. UI cannot run end to end until EPIC-02. |
| D-02 | PENDING to ACTIVE trigger | Manual platform-admin action now; automatic on owner activation is added with EPIC-02. |
| D-03 | Lifecycle matrix | See section 2. |
| D-04 | Required metadata | name, slug, optional description, owner contact email. |
| D-05 | tenant_settings | Table only, no API until setting keys are defined. |
| D-06 | Extra endpoint | `PATCH /api/v1/tenants/{id}` for name/description/owner contact; slug is immutable. |
| D-07 | Audit table | Minimal `governance.audit_logs` created here (with `details_json`); EPIC-11 extends it. |
| D-08 | RLS on `platform.tenants` | Not in this epic (platform admins need cross-tenant reads). Revisit with the first tenant-owned tables. |
| D-09 | FR-TEN-005 tenant self-view | Deferred to EPIC-02 (needs tenant membership). |
| D-10 | Slug and reason rules | Slug lowercase `a-z0-9-`, 3 to 63 chars, reserved words rejected in the service layer; reason required for SUSPENDED and CLOSED. These rules are not in the source documents and need business confirmation. |
| D-11 | Name search | Trigram indexes (`pg_trgm`). |
| D-12 | Build/test evidence | Code is written here; Maven/Testcontainers/Angular builds are run on the developer machine. |
| D-13 | Versions | PostgreSQL 16, Maven, current Angular LTS. Cloud SQL version support still to be confirmed. |

## 2. Lifecycle matrix (D-03)

| From | Allowed targets |
|---|---|
| PENDING | ACTIVE, CLOSED |
| ACTIVE | SUSPENDED, CLOSED |
| SUSPENDED | ACTIVE, CLOSED |
| CLOSED | none (terminal) |

Enforced twice: by the service layer (`TenantStatusPolicy`, Phase 3) and by the database trigger
`platform.enforce_tenant_status_transition()` (V2). Changing the matrix requires changing both, through a new migration.

## 3. Migrations and dependencies

| File | Contents | Depends on |
|---|---|---|
| V1 | schemas `platform`, `governance`; extension `pg_trgm` | none |
| V2 | `platform.tenants`, constraints, indexes, `updated_at` trigger, status-transition trigger | V1 |
| V3 | `platform.tenant_settings` | V2 |
| V4 | `governance.audit_logs`, append-only triggers | V2 |
| V5 | least-privilege grants to the runtime role (Flyway placeholder `app_role`) | V2 to V4, and the runtime role must already exist |

Notes:
- The `vector` extension is deliberately not created (not needed until EPIC-06; see O-003).
- `created_by` and `updated_by` have no FK yet. EPIC-02 must add FKs to `identity.users` in its own migration.
- `governance.audit_logs.outcome` allows SUCCESS, FAILURE, DENIED. This list is a proposal; EPIC-11 may extend it.
- Runtime role: not superuser, no BYPASSRLS, owns nothing. It has no DELETE on tenants and only INSERT/SELECT on audit logs.
- `slug` is `VARCHAR(63)` (the starter DDL used 100) to match the approved 3 to 63 rule.
- Flyway must run as an owner/migrator role, never as the runtime role.

## 4. Tenancy approach for development (shared-schema, not final)

Development uses one shared database and schema with logical isolation. This is **not** assumed to be the production topology.
Remaining isolation decisions (ADR candidates, see O-001): shared vs schema-per-tenant vs database-per-tenant; RLS
policy design and transaction-scoped tenant context; object-storage and vector-index partitioning. `platform.tenants`
itself is a platform-level table and is intentionally not tenant-scoped.

## 5. Validation evidence for Phase 2

- All five migrations applied cleanly to a fresh PostgreSQL 16.15 instance.
- 52 behavioural checks passed against that instance: slug/name/email/status constraints, duplicate slug, all allowed and
  all rejected lifecycle transitions (including CLOSED terminal), `updated_at` trigger, per-tenant setting uniqueness and
  FK, audit append-only for both the runtime role and the owner, runtime least-privilege.
- **Not yet run:** `TenantSchemaMigrationIT` (Maven + Testcontainers). The authoring environment had no network for
  dependencies and no reachable Docker daemon. The test mirrors the checks above and must be run locally.
- The Spring Boot parent version `3.5.7` in `pom.xml` could not be resolved here; confirm it is a valid current 3.5.x patch.
