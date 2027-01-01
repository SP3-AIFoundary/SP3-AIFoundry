# EPIC-11 Audit and governance: Phase 1 analysis and plan

Status: analysis only. **Nothing is built.** Decisions E-01 to E-14 need your answer (or "approve defaults"). Where a decision is a legal or contractual one (retention periods, legal hold rules), I do not pick a value: the default is "off until you choose".
Sources: consolidated documentation (FR-AUD-001, FR-AUD-002, FR-TEN-004, "Audit at minimum" list and "Privacy and retention" list in SECURITY_AND_GOVERNANCE, the Auditor persona, the document deletion flow, `GET /audit-logs`, the screens Audit (platform) and Audit Logs (tenant), open item O-007), and the code as it is today.

## 1. Requirements
| ID | Requirement | Source |
|---|---|---|
| R-01 | Security-relevant administrative and data-access events are auditable | FR-AUD-001 |
| R-02 | Each record identifies actor, tenant, action, resource, time and outcome | FR-AUD-002 |
| R-03 | Tenant lifecycle changes are audited | FR-TEN-004 |
| R-04 | Minimum events: login and authentication; user and role changes; tenant lifecycle; document upload, access-policy change and deletion; assistant create, update, publish; model configuration; usage quota changes; security-relevant failures and administrative access | SECURITY_AND_GOVERNANCE §7 |
| R-05 | Audit records are append-only for ordinary application users; retention and access policy are defined | §7 |
| R-06 | Tenants see their own events (screen "Audit Logs"); the platform searches security and administrative events (screen "Audit") | screens, `GET /audit-logs` |
| R-07 | An Auditor / Compliance user can review permitted audit and governance records | personas |
| R-08 | Document deletion: block retrieval, remove chunks and vectors, delete the original per retention and legal-hold rules, record completion | document deletion flow |
| R-09 | Conversation retention and deletion; export and offboarding; data classification (to be defined before production) | §8, O-007 |

**Not this epic:** deployment and backups (EPIC-12), security testing, performance and AI evaluation records (EPIC-13), legal text (data processing terms, breach notification, residency: these are your legal and security reviewers' to write; I deliver the mechanisms and a checklist).

## 2. What exists and what is missing
**Exists**
- `governance.audit_logs` (V4): `tenant_id` (nullable), `actor_user_id` (FK), `action`, `resource_type`, `resource_id`, `outcome` (SUCCESS, FAILURE, DENIED), `details_json`, `trace_id`, `created_at`. Append-only by trigger for everyone including the table owner; the application role has SELECT and INSERT only.
- `AuditRecorder` with two modes (same transaction, or independent so a failure is still recorded). About 90 distinct actions across authentication, tenants, users and roles, models, knowledge bases, documents, departments, assistants, chat, retrieval, plans and subscriptions. Details hold ids, codes and counts only by convention.
**Missing**
1. **No way to read the log.** No endpoint, no screen, no permission. Nobody can use the audit trail today except by SQL.
2. **No row-level security on `audit_logs`.** Every other tenant table has it. Fine while nothing reads it; a viewer must not be built on top of it as it stands (any query as the application role sees every tenant).
3. **`DENIED` is never recorded.** Refused access (missing permission, other tenant's id, platform endpoint without the role) leaves no trace. "Security-relevant failures" is only partly covered (failed logins, locked accounts, refresh-token reuse, rejected tenant status changes).
4. **Document deletion does not exist.** Documents can only be archived and restored (decision C-04 of EPIC-04: no hard delete). The documented deletion flow (R-08) is therefore unbuilt.
5. **No retention anywhere.** Conversations stay until their owner deletes them (I-07), usage records forever (U-12), audit forever, expired invitations and refresh tokens are not cleaned. There is no purge job.
6. **Administrative access is not audited** (for example a platform operator opening a tenant's users or subscription).
7. **The convention "no personal data in details" is not enforced** by anything except review.
8. No governance policy tables (retention settings, legal hold) and no data-classification record.

## 3. Risks that need your attention first
1. **Retention periods are legal decisions** (O-007). I will build the mechanism with every period switched off. You, with your legal adviser, choose the numbers. Purging is destructive and cannot be undone.
2. **An audit trail can leak.** Details can accidentally hold personal data or text. The viewer shows names, not e-mail addresses, and I propose a guard that refuses known sensitive keys and e-mail-shaped values when an event is written (E-07). Tenants must never see platform-only events or other tenants' rows; this is enforced in the database, not only in the API.
3. **Enabling row-level security on a table that is written from many places can break writes.** Failed logins, bootstrap and background jobs write audit rows with no tenant context. The policy must allow every insert and restrict only reads. I will test every writer path against a real database before delivering.
4. **Purging and the append-only rule conflict on purpose.** Audit rows cannot be deleted by the application. Any audit retention must be a separate, controlled database procedure (detach and archive by month), not a button. I propose none in the application (E-05).
5. **Volume.** Logging every refused request (E-06) can flood the table, and an attacker can cause it. Default: record refused access only for sensitive cases, with a cap per actor and minute.
6. **Legal hold must beat deletion everywhere:** document deletion, conversation purge, usage purge. One missed path breaks the guarantee. A single check used by all purge and delete code, with tests that each path refuses while a hold is on.
7. **Deleting a document for good removes evidence of what an assistant answered from.** Answers keep source references; a deleted document shows as "no longer available" (as for unreadable sources today).
8. **Platform operators looking at tenant audit trails is itself sensitive.** Default: they may, every such read is audited with the tenant and filters, never the content of rows.

## 4. Proposed design (nothing built)
**Audit viewer**
- `GET /api/v1/audit-logs` (tenant): filters `from`, `to`, `action`, `actorUserId`, `resourceType`, `resourceId`, `outcome`; newest first; keyset paging (max 100 per page); period at most 92 days per request. Shows actor by display name (never e-mail), action, resource, outcome, time, trace id and the details map. Permission `TENANT_AUDIT_READ` (E-01).
- `GET /api/v1/platform/audit-logs` (platform): same filters plus `tenantId`; includes platform events that belong to no tenant. Permission `PLATFORM_AUDIT_READ`.
- `GET /api/v1/audit-logs/actions`: the catalogue of action names with plain-language descriptions, for the filter lists.
- Export: CSV of the filtered result, at most 10 000 rows, audited (`AUDIT_EXPORTED`, filters and row count only) (E-04).
- Database: row-level security on `audit_logs` (anyone may insert; a tenant reads only its own rows; platform scope reads all; the append-only triggers stay), indexes for the filters, two new permissions.
**Coverage**
- Fill the gaps in R-04: refused access for sensitive cases (E-06), administrative access by platform operators (E-08), document deletion (below). A catalogue document and a test that every action name used in code is listed in the catalogue.
- Details guard (E-07).
**Governance**
- `governance.retention_policies` (per tenant, every period empty = keep): `conversation_days`, `usage_record_days`, `document_deleted_object_days` where relevant. A tenant owner sets their own within platform minimum and maximum bounds (E-09). A daily job purges what exceeds a set period; each run writes an audit event with counts only. Daily totals in `usage_daily` are kept when raw usage records are purged.
- `governance.legal_holds` (per tenant, E-10): while a hold is on, no purge runs and no permanent document deletion is accepted for that tenant. Set and lifted by named permission, audited.
- **Permanent document deletion** (E-11): a tenant owner or administrator with `TENANT_DOC_MANAGE` deletes an archived document: retrieval stops at once, chunks and vectors are removed, stored files are deleted, the document row stays as a tombstone (name, size, who, when) so that history and citations make sense, deletion recorded. Refused under legal hold.
- Housekeeping job for expired invitations and refresh tokens (E-12).
- Data classification table in the documentation (what kinds of data the platform holds, where, how long): a document, not code (E-13).
- Offboarding export of a closed tenant: not built here, listed as a decision for later (E-14).

## 5. Decisions needed (my default first)
| ID | Question | Default | Alternatives |
|---|---|---|---|
| E-01 | Who may read a tenant's audit trail? | New permission `TENANT_AUDIT_READ` for tenant owner and administrator only | Also a new role "Auditor" (read-only: audit, subscription and usage); or owner only |
| E-02 | Who may read platform-level audit? | New `PLATFORM_AUDIT_READ` for platform administrator | Split read of tenant trails from platform events |
| E-03 | May platform operators read a tenant's audit trail? | Yes, through the platform endpoint, and every such read is itself audited | No: tenants only |
| E-04 | Export? | CSV, max 10 000 rows, audited | None; or JSON as well |
| E-05 | Audit retention in the application? | None: audit is kept; a documented, controlled DBA procedure (monthly detach and archive) is the only way to remove old rows | A purge job (needs a trigger exception: not recommended) |
| E-06 | Record refused access (`DENIED`)? | Only sensitive cases: platform endpoints without the role, attempts to reach another tenant's resource id, refused audit or export reads; at most 20 per actor per minute | Every 403; or none |
| E-07 | Guard against personal data in audit details? | Yes: refuse keys such as email, password, token, secret, question, answer, comment and values that look like an e-mail address; log and drop, never fail the business action | Review only |
| E-08 | Audit administrative access by platform operators? | Yes for: reading a tenant's audit trail, users, subscription and model access; one event per request with tenant id only | Only audit trail reads |
| E-09 | Who sets retention periods? | Tenant owner, within bounds the platform sets (platform minimum and maximum). **All periods empty (keep) until you give numbers** | Platform only; or fixed periods |
| E-10 | Legal hold scope? | Per tenant; set and lifted by the tenant owner and by a platform administrator; blocks every purge and permanent deletion | Per knowledge base or per document |
| E-11 | Build permanent document deletion now? | Yes, as described, only for archived documents, refused under hold | Later; archive only |
| E-12 | Clean expired invitations and refresh tokens? | Yes: delete rows older than 30 days past expiry | Keep |
| E-13 | Data classification | A table in the documentation for you to review | Skip |
| E-14 | Offboarding export for closed tenants | Not in this epic; I list what it would need | Build a bounded export of documents and conversation metadata |

## 6. Phases
1. **Analysis** (this document).
2. **Database:** V30 and V31: row-level security and indexes on `audit_logs`, permissions and grants, `retention_policies`, `legal_holds`, deletion tombstone columns; SQL checks against PostgreSQL 16 including every existing audit writer path.
3. **Backend:** audit viewer and export, details guard, coverage gaps and catalogue test, retention jobs, legal hold, document deletion, tests.
4. **Angular UI:** Admin UI Audit page; Customer Studio Audit Logs page, Governance page (retention, legal hold), delete action on archived documents.
5. **Verification and documentation:** API spec, completion report, data classification table, controlled audit-archive runbook.

## 7. What I need from you
- "approve defaults", or your answers to E-01 to E-14.
- **Retention numbers (days) for conversations and usage records, and platform minimum and maximum bounds**, only if you want purging enabled now. Without numbers, nothing is ever purged.
- Whether your legal adviser needs anything else on the §8 list before production.
