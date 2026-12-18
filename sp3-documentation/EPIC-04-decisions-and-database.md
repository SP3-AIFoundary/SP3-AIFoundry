# EPIC-04 Phase 2: decisions and database

Status: migrations and migration test written. The migrations passed 53 checks on PostgreSQL 16 in the authoring sandbox; `KnowledgeSchemaMigrationIT` and the updated `IdentitySchemaMigrationIT` have **not been run** (they need your `mvn clean verify`).

## Decisions (approved by the owner on 2026-12-18 as "approve with recommended defaults")
C-01 package inside the existing service; C-02 new Angular app `sp3-customer-studio-ui` (Phase 4); C-03 `TENANT_KB_READ` to owner, admin, member, reviewer, `TENANT_KB_MANAGE` to owner and admin, nothing for platform administrators;
C-04 ACTIVE and ARCHIVED, reversible, never deleted; C-05 names unique per tenant ignoring case, archived names stay reserved; C-06 archived knowledge bases cannot be edited;
C-07 changes only while the tenant is ACTIVE, reading unless CLOSED; C-08 name 1 to 200 characters, description up to 2000, no per-tenant limit; C-09 no per-KB settings; C-10 all tenant users with read permission see all knowledge bases;
C-11 ETag and `If-Match`; C-12 no document counts yet.

## Migrations
| File | Content |
|---|---|
| `V14__knowledge_bases.sql` | Creates schema `knowledge` (it did not exist) and `knowledge.knowledge_bases`: id, tenant, name, description, status, created and updated actor and time, archive actor and time, version. Unique `(tenant_id, kb_id)`; unique `(tenant_id, lower(name))`. Checks: trimmed name of 1 to 200 characters, no control characters, description length, status, archive columns set exactly when ARCHIVED. Triggers: `updated_at`; identity and creation details immutable; archived rows read-only; **writes only while the tenant is ACTIVE** |
| `V15__knowledge_permissions.sql` | `TENANT_KB_READ`, `TENANT_KB_MANAGE` and their grants (C-03) |
| `V16__knowledge_grants_and_row_level_security.sql` | Runtime role gets SELECT, INSERT, UPDATE (never DELETE or TRUNCATE). Row-level security on tenant, with **no platform-scope clause**: platform administrators cannot see tenant knowledge bases through this table |

Consequences for existing tests: `IdentitySchemaMigrationIT` counts change (permissions 12 to 14, owner 4 to 6, admin 4 to 6, member 0 to 1, reviewer 0 to 1).

## Where each rule is enforced
In the database (this phase): name format, case-insensitive uniqueness, status values, archive columns, immutability, archived read-only, active-tenant rule, tenant isolation (row-level security), no deletion.
In the service (Phase 3): permissions, NFC normalisation of names, `If-Match`, friendly error codes (`KB_NAME_CONFLICT`, `KB_ARCHIVED`, `TENANT_NOT_ACTIVE`), audit, reading rules for CLOSED tenants (C-07).

## Not decided here, noted
- Restoring is refused by the database if the tenant is not ACTIVE, which matches C-07.
- The runtime role needs no new privilege on `platform.tenants`; the active-tenant trigger reads it with the grant it already has.
- If a tenant is closed later, its knowledge bases stay as they are (archive-style end state is a tenant lifecycle concern, EPIC-01).
