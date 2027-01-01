# EPIC-11 completion report: audit and governance

## Status
Phases 1 to 4 delivered and confirmed by the user ("All green": `mvn clean verify`, Admin and Studio `npm test`; Studio 400 tests passed).
Not yet confirmed by evidence: `npm run build` for both UIs. Production readiness is NOT claimed; see limitations.

## Delivered
Migrations V30, V31; governance backend (audit query and export, retention, legal hold, permanent document deletion, retention job, denied-access auditing); Admin and Studio screens; tests; docs `EPIC-11-decisions-and-database.md`, `EPIC-11-backend-notes.md`, `EPIC-11-api-spec.md`, `EPIC-11-admin-and-studio-ui.md`.

## Setup
1. Apply migrations with the normal Flyway run (V30, V31).
2. Sign in as a tenant owner to see Retention and Audit logs; as a platform admin for Audit and Retention in the Admin UI.
3. Retention job: off by default. Set `sp3.governance.retention-job.enabled=true` (cron `sp3.governance.retention-job.cron`, default `0 30 2 * * *`) only after periods are decided. Every period starts empty, so nothing is deleted until a tenant owner sets one inside platform bounds.

## Data classification of what the audit trail holds
| Data | In audit trail? | Rule |
|---|---|---|
| Ids, action codes, outcome, counts, trace id, time | Yes | Kept. |
| Actor display name | Shown in reads | Resolved at read time. |
| Document text, questions, answers, feedback comments, vectors, instructions, credentials | Never | `AuditDetailsGuard` removes disallowed details. |
| Legal-hold reason | Not in audit details | Stored on the hold, readable by the tenant owner and platform operators. |

## Behaviour changes to be aware of
- Conversations cannot be deleted by their owners while a legal hold is active (the delete removes nothing).
- Usage records and conversations can be removed by the retention job once a period is set.
- Invitations are purged 30 days after expiry.
- Deleted documents leave quota counts; their files are removed from storage.
- Platform operators reading a tenant's trail is itself recorded and visible to that tenant.

## Controlled audit archive (decision E-05): proposed runbook
The audit trail is append-only and nothing in the product deletes it. Moving old entries elsewhere is a manual, controlled DBA task: (1) written approval from the data owner; (2) check no legal hold applies to the tenants concerned; (3) export the period via the CSV endpoint or a database dump and verify the row count and checksum; (4) store the copy in approved storage; (5) only then remove rows using the migrator role in a reviewed, recorded change; (6) note the action in the change log. The archive period is a legal decision that has not been given, so no number is set here.

## Known limitations and open decisions
- A permanently deleted document's file name stays reserved in its knowledge base (`kb_documents` has no DELETE grant). Option: a narrow migration allowing tombstone link deletion, with a change to the EPIC-05 schema test. Needs your decision.
- Legal retention periods and the audit archive period: you must supply them.
- The CSV export is capped at 10 000 rows; narrow the period for more.
- Independent security review of authentication, DB password rotation (password is in git history) and open item F-12 remain pending.
- Untested against real production data volumes; no load test was run.
