# EPIC-02 Authentication and RBAC: decisions and database notes

Status: database (V6 to V10) validated on PostgreSQL 16 and by `IdentitySchemaMigrationIT`; all phases complete. See `EPIC-02-completion-report.md`.
Analysis and open-decision options: `EPIC-02-analysis-and-plan.md`.

## 1. Approved decisions

The owner approved all recommended defaults (A-01 to A-18) and supplied the role list for A-05.

| ID | Decision in force |
|---|---|
| A-01 | Application-managed authentication inside Platform Core, own signed JWTs, OIDC-compatible token format |
| A-02 | Access token 15 min; refresh 8 h idle and 7 d absolute; configurable; permissions read from the database on every request |
| A-03 | Argon2id; minimum 12 characters; common-password deny list; lockout after repeated failures |
| A-04 | One `identity.users` table with `user_type` PLATFORM or TENANT; platform operators hold platform roles |
| A-05 | Five system roles (section 2). No tenant-defined roles yet |
| A-06 | A TENANT user may belong to several tenants; the token carries one active tenant; membership checked on every request |
| A-07 | Invitation delivery behind an interface; real e-mail provider deferred; local development writes the link to a protected local file, never to logs; invitation expiry 7 days |
| A-08 | Tenant becomes ACTIVE automatically when its owner activates the account (system actor in the audit log) |
| A-09 | Suspended or closed tenant: its users cannot sign in, refresh or call APIs; platform operators are unaffected |
| A-10 | First platform administrator created by a one-time setup action using environment-supplied credentials, forced password change; nothing stored in migrations |
| A-11 | No self-service password reset yet; administrator-triggered re-invitation only |
| A-12 | Login throttling and lockout, configurable |
| A-13 | Audit events: login success and failure, logout, refresh reuse, invitation created, accepted and revoked, user created, updated and deactivated, role assigned and removed, denied access |
| A-14 | Refresh token in an HttpOnly, Secure, SameSite cookie with CSRF protection on refresh and logout; access token in memory |
| A-15 | MFA and SSO out of scope |
| A-16 | Platform admin portal only; customer-facing user management and tenant self-view (FR-TEN-005) stay deferred until the customer app exists |
| A-17 | Row-level security added now for `identity.tenant_users` and `identity.user_roles` |
| A-18 | New library versions verified before use |

## 2. Roles and permissions (A-05)

Only permissions for features that exist today are created. Reports, settings, payments, document work and review are later
epics; each adds its own permissions and grants them to these roles. Convention: **owner receives every tenant permission**,
**platform administrator every platform permission**.

| Role | Scope | Intent as given | Permissions today |
|---|---|---|---|
| `PLATFORM_ADMIN` Platform administrator | Platform | System-wide access; for tenants: reports, settings, payments | `PLATFORM_TENANT_READ`, `PLATFORM_TENANT_MANAGE`, `PLATFORM_TENANT_USER_READ`, `PLATFORM_USER_READ`, `PLATFORM_USER_MANAGE` |
| `TENANT_OWNER` Tenant owner | Tenant | Access to every activity of the tenant | `TENANT_USER_READ`, `TENANT_USER_MANAGE`, `TENANT_ROLE_READ` |
| `TENANT_ADMIN` Tenant administrator | Tenant | Creates settings, sees reports (also manages users, FR-IAM-003) | `TENANT_USER_READ`, `TENANT_USER_MANAGE`, `TENANT_ROLE_READ` |
| `TENANT_MEMBER` Tenant member | Tenant | Uses the facilities, for example generating reports | none yet |
| `TENANT_REVIEWER` Tenant reviewer | Tenant | Reviews members' work where needed | none yet |

Points to confirm (my reading of the role descriptions; none changes the schema):
1. "Every tenant activity" for the owner means every activity **inside the owner's own tenant**, never other tenants.
2. Owner and administrator are identical today. They will differ when settings, reports and billing exist. Until then the proposed
   rule for Phase 3 is that **only an owner can assign or remove the owner role**; an administrator cannot grant themselves more power.
3. Members and reviewers can sign in and see their own profile but hold no permissions until the features they use exist.
4. Inviting the first tenant owner is covered by `PLATFORM_TENANT_MANAGE`.
5. The platform administrator can read the users of any tenant (`PLATFORM_TENANT_USER_READ`) but cannot act as them.

## 3. Migrations and dependencies

| File | Contents | Depends on |
|---|---|---|
| V6 | `identity` schema: `users`, `permissions`, `roles`, `role_permissions`, `tenant_users`, `user_roles`, `platform_user_roles`; type, scope and immutability guards | V2 (tenants, `set_updated_at`) |
| V7 | `invitations`, `refresh_tokens` (token hashes only) | V6 |
| V8 | Foreign keys from `tenants.created_by/updated_by` and `audit_logs.actor_user_id` to `identity.users`; stops with a clear message if pre-authentication rows exist | V2, V4, V6 |
| V9 | Seeds the 8 permissions and 5 roles and their grants | V6 |
| V10 | Runtime-role grants and row-level security on `tenant_users` and `user_roles` | V5 pattern; the runtime role must already exist |

Design notes:
- **Scope safety in the database:** composite foreign keys stop a platform permission being attached to a tenant role, a platform role being assigned as a tenant role, and the reverse; triggers stop platform operators becoming tenant members and tenant users holding platform roles; `user_type` cannot change.
- **Credentials:** `password_hash` is null until invitation acceptance; an ACTIVE user must have one. Invitations and refresh tokens store SHA-256 hashes only.
- **Audit:** the existing table already allows a null actor for failed logins and system actions; V8 only adds the foreign key.
- **Users are never deleted** (no DELETE grant); DEACTIVATED is the end state. Roles and permissions can be changed only by migrations. The runtime role may DELETE only on `user_roles`, `platform_user_roles` and `refresh_tokens`.
- **Row-level security** uses transaction-local settings the application must set: `sp3.tenant_id` (acting tenant), `sp3.user_id` (verified user, lets a user read their own memberships before choosing a tenant) and `sp3.platform_scope` (`on` only for a verified platform operator). With nothing set, no rows are visible. The migration role owns the tables and is not subject to the policies; the runtime role is. This is defence in depth, not a replacement for service-layer authorisation.
- **Existing data:** V8 refuses to run if EPIC-01 left tenant rows or audit rows with actors (only possible from pre-authentication development data). Remove that data, or create matching users, and run again. Nothing is deleted automatically.
- **EPIC-01 tests** were updated: their actor must now be a real row in `identity.users`.

## 4. Validation evidence

- V1 to V10 applied cleanly to a fresh PostgreSQL 16.15 database in the authoring sandbox, using a non-superuser owner role and a separate runtime role.
- 77 behavioural checks passed: constraints, scope guards, seed matrix, invitation and refresh-token rules, actor foreign keys, runtime-role privileges, and RLS (no context, tenant, user and platform contexts, cross-tenant insert, update and delete, no context leak after the transaction, runtime role without BYPASSRLS).
- V8's guard produced its explicit error on a database holding old tenant rows.
- **Not yet run:** `IdentitySchemaMigrationIT` (the Maven version of the same checks) and the updated EPIC-01 integration tests. The authoring sandbox cannot run Maven. Please run `mvn clean verify`; the earlier 41 tests plus the 13 new ones (54 in total) should pass.
