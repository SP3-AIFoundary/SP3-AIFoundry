# EPIC-07 Phase 2: decisions and database

Decisions G-01..G-12 were taken with my recommended defaults ("approve defaults", 2026-12-21). This phase adds the tables and the one access rule. Nothing in the running service uses them yet (Phase 3).
**No setup step is needed** (no extension, no superuser). Flyway applies V22 and V23 on the next start.

## Migrations
| File | Content |
|---|---|
| `V22__departments_and_document_access.sql` | `identity.departments`, `identity.user_departments`, `knowledge.documents.access_mode`, `knowledge.document_acl`, the rule `knowledge.readable_documents` and `knowledge.can_read_document` |
| `V23__department_and_access_grants_and_row_level_security.sql` | grants (no UPDATE on the access list or on department members), tenant row-level security, EXECUTE on the rule for the app role only |

## The rule in plain words (G-02, G-03)
- Every document is `TENANT` (all readers of the tenant, as before; **every existing document keeps this**) or `RESTRICTED`.
- A `RESTRICTED` document can be read only by the users listed on it and by members of the departments listed on it. Nobody else, including owners and admins.
- A `RESTRICTED` document with an empty list is readable by **nobody**. It never turns public by itself.
- Only an ACTIVE member of the tenant can read anything. Deactivated and invited users, users of other tenants and a missing user (NULL) get nothing.
- One permission, READ. No deny rules. Managing documents stays with `TENANT_DOC_MANAGE`.

## Refinements and design notes (please read)
1. **Small change to G-02.** The plan said "no rows = whole tenant, rows = restricted". Built instead: an explicit `access_mode` column. The visible behaviour is the same, but removing the last row of a list can no longer make a document public by accident. A trigger refuses access rows on a `TENANT` document (set `RESTRICTED` first, then add rows).
2. **A department that protects a document cannot be deleted** (foreign key `RESTRICT`). Otherwise deleting it would leave the document with no reader group. The API will answer 409 `DEPARTMENT_IN_USE`. Deleting an unused department also removes its memberships.
3. **ACL columns.** The documents' data model names `principal_type, principal_id`. Here `principal_id` is split into `user_id` and `department_id` so each has a real tenant-keyed foreign key; a single polymorphic id could point at another tenant's row. A check allows exactly one of them.
4. **One rule, two forms.** `readable_documents(tenant, user)` returns the readable document ids; `can_read_document` asks about one. A scalar function with subqueries is not folded into the calling query by PostgreSQL (one call per chunk, slow). The set-returning form is folded in, which a test confirms in the query plan. Phase 3 lists, detail and search all join to it, so they cannot disagree.
5. **The rule runs with the caller's row-level security** (not SECURITY DEFINER), so even a wrong tenant argument cannot read another tenant's rows.
6. Departments belong to the tenant and have no archive state; they are deleted when unused.

## Tables
- `identity.departments(department_id, tenant_id, name 1..100 unique per tenant ignoring case, description <= 500, audit columns, version)`.
- `identity.user_departments(tenant_id, user_id, department_id, added_by, added_at)`; both keys carry the tenant.
- `knowledge.document_acl(acl_id, tenant_id, document_id, principal_type USER or DEPARTMENT, user_id, department_id, permission READ, created_by, created_at)`; unique per document and principal.

## What was and was not verified
- **78 SQL checks (new)** passed on PostgreSQL 16 in my sandbox, together with the 90 EPIC-06 checks and the 93 EPIC-05 checks run against the new migrations. They cover the constraints, tenant keys, the rule for every kind of reader, changes taking effect at once, the query plan, grants and row-level security.
- `DocumentAccessSchemaMigrationIT` (7 tests, same scenarios against your PostgreSQL) was syntax-scanned only; its first real run is yours. These migrations need no pgvector function beyond what V20 already requires.
- Not yet verified: the API, the list and search integration (Phase 3), screens (Phase 4), performance with many documents.
