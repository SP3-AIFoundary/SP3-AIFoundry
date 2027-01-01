# EPIC-11 Audit and governance: decisions and database (Phase 2)

Status: Phase 2 delivered. Decisions E-01 to E-14 were approved as proposed ("approve defaults"). Migrations: `V30`, `V31`.

## What the migrations do

| Area | Change |
|---|---|
| Audit log | Row-level security (V31). Anyone can append (a failed sign-in has no tenant and no user). Reading: own tenant only; platform scope also sees events without a tenant. Still append-only: no UPDATE or DELETE or TRUNCATE for the app role, triggers for everyone (V4). Four extra indexes for the viewer filters (V30). |
| Permissions (27 in total) | `PLATFORM_AUDIT_READ`, `PLATFORM_GOVERNANCE_MANAGE` (platform admin); `TENANT_AUDIT_READ`, `TENANT_GOVERNANCE_READ` (owner, admin); `TENANT_GOVERNANCE_MANAGE` (owner). Platform admin 12, owner 15, admin 14, member and reviewer 3. |
| Retention | `governance.retention_bounds` (platform min/max days, seeded **empty**), `governance.retention_policies` (per tenant, **empty = keep for ever**). Nothing in the migrations picks a period. |
| Legal hold | `governance.legal_holds` (one row per tenant, kept after lifting) and `governance.legal_hold_active(tenant)`, a SECURITY DEFINER function with a fixed search path, so the answer does not depend on what the caller may see. |
| Document deletion | Status `DELETED` with `deleted_by`, `deleted_at`; a tombstone row stays (citations keep pointing at it). Only an ARCHIVED document can be deleted, never under a hold, never restored. `document_versions.object_deleted_at` records that the stored file is gone; same hold rule. `readable_documents` excludes DELETED. |
| Retention job | `usage.usage_records` stay append-only except that DELETE is allowed when `sp3.retention_job = 'on'`; policies on conversations and usage records let the job delete only rows older than the tenant's own period, with no hold, one tenant at a time. |
| Housekeeping | `identity.invitations` can be deleted only 30 days after they expired (trigger). Refresh tokens already allowed deletion. |

## Behaviour changes to flag

1. While a legal hold is active, a person's own "delete conversation" (EPIC-09) deletes nothing. Phase 3 will report it as a clear conflict (409) instead of a silent no-op.
2. Audit reads with the runtime role now need a tenant or platform context. Integration tests read audit rows through a new `TestDatabase.adminJdbc()`.
3. App role now has DELETE on `usage.usage_records` and `identity.invitations`, limited by policy/trigger as described.

## Tests changed
`IdentitySchemaMigrationIT` (permission counts, invitation delete message), `SubscriptionUsageSchemaMigrationIT` (DELETE grant now exists but no policy allows a normal delete), `ConversationSchemaMigrationIT` (retention policies are per tenant), `AuthApiIT`, `ModelRegistryApiIT`, `UserManagementApiIT`, `TenantApiIT` (18 audit reads through the admin JdbcTemplate). New: `AuditGovernanceSchemaMigrationIT`.

## Verification honestly stated
Run here on a temporary PostgreSQL 16 (pgvector column swapped for `real[]`): 87 SQL checks passed covering every audit writer path, RLS isolation, append-only, bounds, policies, hold, tombstone rules, retention-job deletes, invitation guard. The earlier assistant and conversation scripts pass except one check that counted user-based policies (changed deliberately, see above), and the usage script's two expectations about DELETE (changed deliberately). **The Java integration tests could not be run here** (no Maven or Docker); please run `mvn clean verify`.
