# EPIC-11 API specification: audit and governance

Base path `/api/v1`. All calls need a bearer token. The tenant always comes from the verified token, never from a request field.
Errors use the common body `{code, message, traceId, details[{field,message}]}`. Live OpenAPI is served by springdoc.

## Conditional updates
`PUT` calls on governance resources use `If-Match: "<version>"`. Missing header: 428 `IF_MATCH_REQUIRED`. Unreadable: 400 `INVALID_IF_MATCH`.
Stale: 409 `GOVERNANCE_VERSION_CONFLICT`. Version `"0"` means "nothing stored yet". The UIs always send it.

## Audit trail
| Method and path | Permission | Notes |
|---|---|---|
| GET `/audit-logs` | TENANT_AUDIT_READ | Tenant's own trail. |
| GET `/audit-logs/actions` | TENANT_AUDIT_READ or PLATFORM_AUDIT_READ | `{actions:[...]}` for the filter list. |
| GET `/audit-logs/export` | TENANT_AUDIT_READ | CSV (UTF-8 with BOM), at most 10 000 rows, file `audit-trail.csv`, headers `X-Export-Rows`, `X-Export-Truncated`. |
| GET `/platform/audit-logs` | PLATFORM_AUDIT_READ | Optional `tenantId`. Each read is itself audited (`AUDIT_VIEWED_BY_PLATFORM`). |
| GET `/platform/audit-logs/export` | PLATFORM_AUDIT_READ | Same CSV rules. |

Filters: `from`, `to` (ISO instants; default last 7 days; at most 92 days), `action`, `actorUserId`, `resourceType`, `resourceId`,
`outcome` (SUCCESS, FAILURE, DENIED), `cursor`, `limit` (1 to 100, default 50).
Response: `{items, nextCursor, from, to, limit}`. Item: `{auditId, occurredAt, tenantId, actorUserId, actorName, actorKind (USER, PLATFORM_OPERATOR, SYSTEM), action, resourceType, resourceId, outcome, details, traceId}`.
A tenant sees platform operators as "SP3 platform operator" with no user id. Details hold ids, counts and codes only (enforced by `AuditDetailsGuard`).
Refused calls (DENIED) are recorded for platform, audit, governance and document-delete paths, at most 20 per person per minute.

## Retention and legal hold (tenant)
| Method and path | Permission | Body / result |
|---|---|---|
| GET `/governance/retention` | TENANT_GOVERNANCE_READ or MANAGE | `{conversationDays, usageRecordDays, bounds{conversation{minDays,maxDays},usageRecord{...}}, version, updatedAt, note}`. `null` days = keep. |
| PUT `/governance/retention` | TENANT_GOVERNANCE_MANAGE | `{conversationDays, usageRecordDays}` both required, null allowed. Must be inside the platform bounds. |
| GET `/governance/legal-hold` | READ or MANAGE | `{active, reason, placedAt, placedByName, liftedAt, liftedByName, version, note}` |
| PUT `/governance/legal-hold` | TENANT_GOVERNANCE_MANAGE | `{active, reason}`; reason 1 to 500 characters when placing. 409 `LEGAL_HOLD_ALREADY_ACTIVE` / `LEGAL_HOLD_NOT_ACTIVE`. |

## Platform governance
| Method and path | Permission |
|---|---|
| GET `/platform/governance/retention-bounds` | PLATFORM_GOVERNANCE_MANAGE or PLATFORM_AUDIT_READ |
| PUT `/platform/governance/retention-bounds` | PLATFORM_GOVERNANCE_MANAGE; body `{conversation{minDays,maxDays}, usageRecord{...}}`; If-Match required |
| GET `/platform/tenants/{id}/governance` | either platform permission; `{retention, legalHold}` |
| PUT `/platform/tenants/{id}/legal-hold` | PLATFORM_GOVERNANCE_MANAGE; same body as the tenant call |

## Permanent document deletion
`DELETE /documents/{id}` with `If-Match` (document version). Permission TENANT_GOVERNANCE_MANAGE (tenant owner). 204 on success, 404 afterwards.
409 `DOCUMENT_NOT_ARCHIVED`, `LEGAL_HOLD_ACTIVE`, `DOCUMENT_VERSION_CONFLICT`.

## Permissions added (27 in total)
PLATFORM_AUDIT_READ, PLATFORM_GOVERNANCE_MANAGE (platform admin); TENANT_AUDIT_READ, TENANT_GOVERNANCE_READ (owner, admin); TENANT_GOVERNANCE_MANAGE (owner only).
