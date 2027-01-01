# EPIC-11 Audit and governance: backend notes (Phase 3)

## Endpoints (details in the API spec delivered in Phase 5)

| Method and path | Permission | Purpose |
|---|---|---|
| `GET /api/v1/audit-logs` | `TENANT_AUDIT_READ` | Own tenant's trail. Filters `from`, `to` (default last 7 days, max 92), `action`, `actorUserId`, `resourceType`, `resourceId`, `outcome`; keyset paging (`cursor`, `limit` 1..100). |
| `GET /api/v1/audit-logs/actions` | `TENANT_AUDIT_READ` | Known action codes (filter drop-down). |
| `GET /api/v1/audit-logs/export` | `TENANT_AUDIT_READ` | CSV, at most 10 000 rows (`X-Export-Truncated`, `X-Export-Rows`); audited as `AUDIT_EXPORTED` (filters and count only). |
| `GET /api/v1/platform/audit-logs` (+ `/export`) | `PLATFORM_AUDIT_READ` | Across tenants or one (`tenantId`), including platform events. Every read is audited as `AUDIT_VIEWED_BY_PLATFORM` and shows in the tenant's trail as "SP3 platform operator". |
| `GET/PUT /api/v1/governance/retention` | read: `TENANT_GOVERNANCE_READ` or manage; write: `TENANT_GOVERNANCE_MANAGE` | Own retention periods (null = keep). ETag / If-Match. |
| `GET/PUT /api/v1/governance/legal-hold` | same | Place (reason required) or lift. |
| `GET/PUT /api/v1/platform/governance/retention-bounds` | read: either platform permission; write: `PLATFORM_GOVERNANCE_MANAGE` | Min/max days a tenant may choose. |
| `GET /api/v1/platform/tenants/{id}/governance`, `PUT .../legal-hold` | `PLATFORM_GOVERNANCE_MANAGE` (read also `PLATFORM_AUDIT_READ`) | Platform view and hold on any tenant. |
| `DELETE /api/v1/documents/{id}` | `TENANT_GOVERNANCE_MANAGE` (owner) | Permanent deletion of an ARCHIVED document. 204. |

## Rules implemented
- **Details guard (E-07):** `AuditDetailsGuard` runs inside `JdbcAuditRecorder`. It drops keys that name secrets or personal data (e-mail, password, token, secret, question, answer, comment, prompt, content ...) and e-mail-shaped values, logs the key name, and never fails the business action. A short allow-list keeps flags such as `mustChangePassword`.
- **DENIED (E-06):** recorded only for refused calls to `/api/v1/platform/**`, `/api/v1/audit-logs*`, `/api/v1/governance/**` and `DELETE /api/v1/documents/**`; at most 20 per person per minute; method and path only.
- **Hold (E-10):** checked in the service and again by the database. Blocks the purge, document deletion and stored-file removal, and a person's own conversation delete.
- **Retention job (E-05, E-09, E-12):** `RetentionService.runOnce()`, scheduled by `RetentionJob` only when `sp3.governance.retention-job.enabled=true` (cron `sp3.governance.retention-job.cron`, default 02:30 daily). **Off by default; no properties file was changed.** It deletes nothing for a tenant without a period. Housekeeping removes invitations and refresh tokens 30 days after they expired and removes stored files of deleted documents that could not be removed at delete time. The audit log itself is never purged by the application.
- **Document deletion (E-11):** chunks and vectors are deleted, status becomes `DELETED` (tombstone), the stored files are removed afterwards (and retried by housekeeping). A deleted document no longer counts towards the document quota or stored bytes, is invisible to lists, search and access, and cannot be restored. Citations that point at it show as "not available".

## Known limitations and open items
1. **File name stays reserved:** a deleted document's row stays in its knowledge base link table (`kb_documents` has no DELETE right by design), so the same file name cannot be reused in that knowledge base. Re-uploading the same *content* under another name works. Open decision: allow a narrow delete of the link for tombstones (needs a new migration and a change to the EPIC-05 schema test).
2. The platform "view" audit is one event per request, so a platform operator paging through a trail creates one event per page.
3. Ordinary 403s (for example a member opening a tenant page they may not see) are not recorded as DENIED, by decision E-06.
4. The retention job runs only inside the application instance that has it enabled; with several instances enable it on one.
5. Integration tests for this phase have not been run in this environment (no Maven or Docker); they need `mvn clean verify`.
