# EPIC-02 User, role and invitation management: backend (slice 3b)

Status: backend verified by the developer (`mvn clean verify`, BUILD SUCCESS, 2026-12-15). See `EPIC-02-completion-report.md`.
(`EPIC-02-backend-auth.md`). Run `mvn clean verify`.

## 1. Endpoints

All need a bearer token. Errors use the standard `{code, message, traceId, details[]}` contract.

### Own tenant (the tenant is taken only from the verified token; there is no tenant parameter anywhere)

| Method and path | Permission | Notes |
|---|---|---|
| `GET /api/v1/users` `?status&q&page&size` | `TENANT_USER_READ` or `TENANT_USER_MANAGE` | Page size 1..100, sorted by name. `q` matches e-mail or name (wildcards are literal) |
| `GET /api/v1/users/{id}` | same | 404 `USER_NOT_FOUND` for unknown users and users of other tenants alike |
| `POST /api/v1/users` `{email, displayName, roles[]}` | `TENANT_USER_MANAGE` | 201, account `INVITED`; 409 `USER_ALREADY_EXISTS` |
| `PATCH /api/v1/users/{id}` `{status: ACTIVE\|DEACTIVATED}` | `TENANT_USER_MANAGE` | Deactivation ends sessions at once and revokes an open invitation |
| `PUT /api/v1/users/{id}/roles` `{roles[]}` | `TENANT_USER_MANAGE` | Replaces the whole role set (at least one) |
| `POST /api/v1/users/{id}/invitation` | `TENANT_USER_MANAGE` | New link for a member who has not accepted; the old link stops working |
| `GET /api/v1/roles` | `TENANT_ROLE_READ` | The four tenant roles with their permissions |

### Platform administrator

| Method and path | Permission | Notes |
|---|---|---|
| `POST /api/v1/tenants/{id}/owner-invitation` `{displayName}` | `PLATFORM_TENANT_MANAGE` | Sent to the tenant's registered owner contact e-mail; the tenant becomes ACTIVE when the owner accepts |
| `GET /api/v1/tenants/{id}/users` | `PLATFORM_TENANT_USER_READ` | Read only |
| `GET /api/v1/platform/users` | `PLATFORM_USER_READ` or `_MANAGE` | |
| `POST /api/v1/platform/users` `{email, displayName}` | `PLATFORM_USER_MANAGE` | Operator gets role `PLATFORM_ADMIN` (the only platform role) |
| `PATCH /api/v1/platform/users/{id}` | `PLATFORM_USER_MANAGE` | Same rules as tenant users |
| `POST /api/v1/platform/users/{id}/invitation` | `PLATFORM_USER_MANAGE` | |

Invitation responses carry `invitation: {expiresAt, deliveryStatus}`. **The link is never returned.** `deliveryStatus` is
`WRITTEN_TO_LOCAL_FILE` (development sender) or `NOT_DELIVERED` (no sender configured; the invitation exists, send a new one once delivery works).

## 2. Rules (proposals, please confirm: see section 4)

1. Only a tenant owner can grant or remove `TENANT_OWNER`, and only an owner can change an owner (roles, status, re-invite).
2. Nobody can change their own roles or status.
3. The last active owner of a tenant (and the last active platform administrator) can never be deactivated or demoted. Because rules 1 and 2 already
   require a second active owner to act, this check only ever fires in a race; it is there so concurrent requests cannot empty the tenant. It is
   covered by a concurrency test (two owners deactivating each other at the same moment).
4. A tenant user always has at least one role. Only the four tenant roles can be assigned; platform roles are refused.
5. Every decision is re-checked in the database inside the transaction (caller is still an active member with `TENANT_USER_MANAGE`).
   A token that was valid a moment ago cannot act after its holder lost access.
6. A user whose invitation was never accepted cannot be "reactivated": a new invitation is sent instead (409 `USER_NOT_ACCEPTED`).
7. A new owner invitation replaces earlier never-accepted owner invitations of the same tenant (for example after the owner contact e-mail was corrected).
8. Owner invitations are refused for suspended or closed tenants (409 `TENANT_NOT_INVITABLE`) and once an owner is active (409 `OWNER_ALREADY_ACTIVE`).

Audit events (never containing e-mail, password or token): `USER_INVITED`, `OWNER_INVITED`, `INVITATION_RESENT`, `ROLES_CHANGED`
(added/removed role codes), `USER_DEACTIVATED`, `USER_REACTIVATED`, `PLATFORM_USER_INVITED`, `PLATFORM_USER_DEACTIVATED`, `PLATFORM_USER_REACTIVATED`.

## 3. Configuration

`sp3.identity.local-invitation-dir` (the `local` profile sets `local-invitations`, which is git-ignored). Each invitation becomes one owner-only file
`invitation-<id>.txt` with `To:`, `Name:`, `Expires:` and `Link:`. Leave it blank elsewhere. A real e-mail sender is added later by registering a bean of
type `InvitationSender`; nothing else changes. Delete the folder when you are done testing: the files contain live invitation links.

## 4. Open decisions raised by this slice

| # | Question | Default used |
|---|---|---|
| A-19 | Owner and admin powers (rules 1 and 2 above) | As listed |
| A-20 | Inviting an e-mail that already has an account (even in another tenant) | Refused with 409. This tells a tenant administrator that the address is registered somewhere. A real "add existing user to my tenant" flow needs a consent design |
| A-21 | Should tenant administrators be allowed to edit a user's display name? | No (the name is shared across tenants) |
| A-22 | Which tenant roles may invite which roles (for example admin inviting admin) | Any manager can grant any role except `TENANT_OWNER` |

## 5. Known limitations

1. No e-mail provider: invitations are only written to the local development folder (or not delivered).
2. A user can belong to one tenant by invitation only (see A-20); multi-tenant membership exists in the schema but cannot be created through the API yet.
3. No tenant switch and no list of a user's tenants at sign-in (slice 3a limitation 2).
4. A tenant can end up without an active owner only through changes made outside this API (for example directly in the database). The
   platform administrator can then send a new owner invitation.
5. Display names and e-mail addresses cannot be edited after the invitation.
6. Not compiled or run in the authoring environment.
