# EPIC-08 Phase 2: decisions and database

Status: Phase 2 (database) delivered. Decisions H-01..H-14 approved on 2026-12-23.

## Approved decisions

| Id | Decision |
|----|----------|
| H-01 | New permissions `TENANT_ASSISTANT_MANAGE` (owner, admin) and `TENANT_ASSISTANT_USE` (all four tenant roles) |
| H-02 | One editable DRAFT; PUBLISHED and SUPERSEDED versions are immutable; publishing moves the current version to SUPERSEDED; an old version can be copied back into the draft |
| H-03 | Access mode ALL or RESTRICTED to listed ROLE and DEPARTMENT principals; set on the assistant, effective at once, audited, not versioned |
| H-04 | Starting mode is ALL, shown plainly in the publish dialog |
| H-05 | Owners and admins get no automatic use of a restricted assistant |
| H-06 | One tenant chat model configuration per version; optional max output tokens and temperature 0..1; no fallback |
| H-07 | 1..10 ACTIVE knowledge bases with the same embedding model; later problems mark "needs attention" and block chat |
| H-08 | Per-version retrieval limit (default 8, max 20), optional minimum similarity, optional abstain message |
| H-09 | Instructions are plain text, up to 4000 characters, required to publish; never written to audit or logs |
| H-10 | Playground is a retrieval preview only; generation arrives with EPIC-09 |
| H-11 | Status DRAFT, PUBLISHED, ARCHIVED; archive and restore return to the earlier state; no hard delete |
| H-12 | Name 1..100 characters, unique per tenant ignoring case; description up to 500; `sp3.assistants.max-per-tenant` default 50 |
| H-13 | `GET /assistants/available` is built now |
| H-14 | If-Match on the assistant, conflict code `ASSISTANT_VERSION_CONFLICT` |

## Migrations

- `V24__assistants.sql`: schema `assistant` and its tables and functions.
- `V25__assistant_permissions_grants_and_row_level_security.sql`: permissions, grants and tenant-only row level security.

### Change to an earlier epic (additive)

V24 adds `uq_tenant_model_configs_tenant_config UNIQUE (tenant_id, config_id)` on `ai_model.tenant_model_configs`. It only adds a constraint (the pair is already unique because `config_id` is the key). It lets a version reference a model configuration with a composite foreign key, so a version can never point at another tenant's configuration.

### Tables

- `assistant.assistants`: name (unique per tenant, ignoring case), description, status, `current_version_id`, `status_before_archive`, `access_mode`, audit columns, `version` for If-Match. Check constraints tie status to the current version and the archive columns. A trigger requires the current version to be PUBLISHED.
- `assistant.assistant_versions`: instructions, model configuration, max output tokens, temperature, retrieval limit, minimum similarity, abstain message. At most one DRAFT and one PUBLISHED per assistant; version numbers are unique. A non-draft version must be complete. A trigger freezes PUBLISHED and SUPERSEDED rows (only PUBLISHED to SUPERSEDED with unchanged content is allowed) and allows deleting only a DRAFT.
- `assistant.assistant_version_knowledge_bases`: the bases of a version. Only a DRAFT version's list can change; at most 10.
- `assistant.assistant_access`: ROLE or DEPARTMENT principals; only valid while the assistant is RESTRICTED. A department used here cannot be deleted (foreign key RESTRICT).

### Usage rule

`assistant.usable_assistants(tenant, user)` returns assistants that are PUBLISHED, where the user is an ACTIVE tenant member holding `TENANT_ASSISTANT_USE`, and the mode is ALL or a role or department of the user is listed. `assistant.can_use_assistant(tenant, assistant, user)` is the single-assistant form. The rule is evaluated at query time, so access changes take effect at once.

### Row level security and grants

Tenant-only policies on all four tables; platform administrators have no access. The app role gets only the grants it needs (no DELETE on assistants; no UPDATE on links and access rows).

## Evidence

- 143 SQL checks against a temporary PostgreSQL 16 (constraints, triggers, immutability, rule, RLS, grants): 143 passed.
- Regression scripts for earlier epics against the same tree: 78, 90 and 93 checks passed.
- `AssistantSchemaMigrationIT` (10 tests) is written but has not run on a real build here (no Maven in the sandbox). The user runs `mvn clean verify`.
- pgvector is not installed in the sandbox, so vector columns were replaced by `real[]` in these checks; the full migration set is exercised by the integration tests.

## Not covered yet

Backend, Studio UI and API spec follow in Phases 3 to 5.
