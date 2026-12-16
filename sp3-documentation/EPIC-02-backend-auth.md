# EPIC-02 Authentication: backend (slice 3a)

Status: backend verified by the developer (`mvn clean verify`, BUILD SUCCESS, 2026-12-15). See `EPIC-02-completion-report.md`.
Slice 3b (tenant-scoped user, role and invitation management APIs, platform operator management) follows.

## 1. How it works

- The Platform Core Service signs and verifies its own access tokens (RS256, 15 minutes). A token carries only `sub` (user id),
  an optional `tid` (active tenant), expiry, id and `token_use=access`. **It carries no roles or permissions.**
- On **every** request the service reloads the user, membership, tenant status, roles and permissions from the database
  (`IdentityJwtConverter` + `IdentityReadService`). Deactivating a user, removing a role or suspending a tenant therefore takes
  effect on the very next request, and a forged claim cannot grant anything. If anything is missing the request is a 401.
- Refresh tokens are random 256-bit secrets, stored only as SHA-256 hashes, rotated on every use, and grouped in a session
  "family". Presenting an already-used token revokes the whole family (theft assumption) and is audited.
- The refresh token travels only in an `HttpOnly`, `Secure`, `SameSite=Strict` cookie scoped to `/api/v1/auth`. Refresh and logout
  also require the header `X-Requested-With: XMLHttpRequest`, which a cross-site form cannot send.
- Passwords: Argon2id, minimum 12 characters, small built-in deny list, not containing the e-mail name. Unknown accounts cost the same
  time as wrong passwords. Every credential failure returns the same 401. After 5 failed attempts (configurable) the account locks for 15 minutes.
- Without a signing key the EPIC-01 deny-all decoder stays active (every token rejected) and the auth endpoints answer
  `503 AUTH_NOT_CONFIGURED`. There is no insecure fallback.

## 2. Endpoints (all under `/api/v1/auth`)

| Method and path | Access | Result |
|---|---|---|
| `POST /login` `{email, password, tenantId?}` | public | 200 `{accessToken, tokenType, expiresIn, mustChangePassword, user}` + refresh cookie; 401 `INVALID_CREDENTIALS`; 409 `TENANT_SELECTION_REQUIRED` |
| `POST /refresh` | cookie + CSRF header | 200 as login; 401 `INVALID_REFRESH_TOKEN`; 403 without the header |
| `POST /logout` | cookie + CSRF header | 204, cookie cleared; revokes the session |
| `GET /me` | any valid token | user, active tenant, roles, effective permissions (for the UI only; the server authorises independently) |
| `POST /change-password` `{currentPassword, newPassword}` | any valid token, also when a change is required | 204; 400 `INVALID_CURRENT_PASSWORD` or validation details; ends all sessions |
| `POST /invitations/accept` `{token, password}` | public | 204; 400 `INVITATION_INVALID` (identical for unknown, used, revoked and expired) |

Behaviours worth knowing:
- A user flagged `mustChangePassword` (the bootstrap administrator) holds **no permissions** until the password is changed.
- Accepting an invitation activates the account and its membership. If the invited user holds the tenant-owner role and the tenant is
  `PENDING`, the tenant becomes `ACTIVE` automatically (decision A-08). Because `tenants.updated_by` must be a real user, the owner is recorded
  as the actor of that status change (the audit entry's reason reads "Initial owner activated the account"), not a separate system actor.
- Audit actions written: `LOGIN_SUCCEEDED`, `LOGIN_FAILED` (reason category only), `ACCOUNT_LOCKED`, `LOGOUT`, `REFRESH_TOKEN_REUSE_DETECTED`,
  `PASSWORD_CHANGED`, `PASSWORD_CHANGE_FAILED`, `INVITATION_ACCEPTED`, `INVITATION_REJECTED`, `BOOTSTRAP_ADMIN_CREATED`. No passwords, tokens or e-mail addresses.

## 3. Configuration

Secrets come only from the environment; nothing is in the repository.

| Variable | Purpose |
|---|---|
| `SP3_JWT_PRIVATE_KEY_FILE` | Path to an RSA (2048 bit or more) private key in unencrypted PKCS#8 PEM. Keep the file outside the repository |
| `SP3_JWT_PRIVATE_KEY` | Alternative: the PEM text itself (literal `\n` allowed). Use a secret manager in deployments |
| `SP3_BOOTSTRAP_ADMIN_EMAIL`, `SP3_BOOTSTRAP_ADMIN_PASSWORD`, `SP3_BOOTSTRAP_ADMIN_NAME` (optional) | First platform administrator, created only if no platform operator exists. **Remove them after the first start** |

Tunables (properties, defaults in code, these are proposals and not requirements from the product documents): `sp3.identity.issuer`,
`access-token-ttl` (PT15M), `refresh-idle-ttl` (PT8H), `refresh-absolute-ttl` (P7D), `invitation-ttl` (P7D), `max-failed-logins` (5),
`lockout-duration` (PT15M), `password-min-length` (12), `refresh-cookie-secure` (true; the `local` profile sets it false for plain HTTP),
`invitation-base-url`.

## 4. Known limitations (slice 3a)

1. Per-account lockout only. There is no per-IP rate limit yet.
2. A user who belongs to several tenants must supply `tenantId`; there is no endpoint listing the choices yet and no tenant switch.
3. The password deny list is a small built-in set, not a breached-password service.
4. Invitations can be accepted but not yet created through the API (slice 3b). Tests insert them directly.
5. Signing-key rotation is not implemented (one key; changing it signs everyone out).
6. Library versions (BouncyCastle 1.85.2 and the Spring Security APIs used) were written without a build and need the first compile.
