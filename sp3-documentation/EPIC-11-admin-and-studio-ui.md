# EPIC-11 user interfaces

## Admin UI (platform operators)
- `/audit` (PLATFORM_AUDIT_READ): filters for tenant, period, action, outcome, resource; "Show older entries"; CSV export with a note when more than 10 000 rows matched.
- `/retention` (PLATFORM_GOVERNANCE_MANAGE to edit, PLATFORM_AUDIT_READ to view): minimum and maximum days for conversations and usage records. Empty = no bound. Bounds never change periods a tenant already set.
- Tenant detail: "Retention and legal hold" panel. Place (reason required) or lift a hold; read-only for audit readers.

## Customer Studio (tenants)
- `/audit` "Audit logs" (TENANT_AUDIT_READ): own trail, filters, load more, CSV export.
- `/governance` "Retention" (TENANT_GOVERNANCE_READ to view, MANAGE to change): periods (empty = keep everything, checked against platform bounds) and legal hold.
- Document page: "Delete permanently" for tenant owners on archived documents, with a confirmation. A legal hold or a stale version is explained in words.

Outcomes are shown as words plus a badge, never colour alone. Errors show the trace reference.
