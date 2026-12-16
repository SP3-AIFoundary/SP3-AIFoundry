# EPIC-02 Authentication and RBAC: Phase 1 analysis and plan

Status: Phase 1 analysis, approved. Kept as the record of the decision options. Outcome: `EPIC-02-decisions-and-database.md`.

Sources: `FUNCTIONAL_REQUIREMENTS.md`, `SECURITY_AND_GOVERNANCE.md`, `API_AND_DEPENDENCIES.md`, `MODULE_INDEX.md`, `DATABASE.md`,
`UI_SCREEN_SPECIFICATIONS.md`, `KNOWN_ISSUES.md` (O-002), `ROADMAP_AND_BACKLOG.md`, and the completed EPIC-01 code and decisions.

**Important gap:** the documentation names EPIC-02 only as "Authentication and RBAC". Unlike EPIC-01, there is no scope list,
acceptance criteria or endpoint list for it. Section 1 is derived from the functional requirements; please confirm it or supply the
EPIC-02 brief.

## 1. Requirements (from the documentation)

| ID | Requirement | Source |
|---|---|---|
| R-01 | Users authenticate before accessing protected functionality | FR-IAM-001 |
| R-02 | Tenant-scoped roles and permissions | FR-IAM-002 |
| R-03 | Customer administrators invite, activate, deactivate and manage users | FR-IAM-003 |
| R-04 | Authorisation enforced on every protected API request | FR-IAM-004 |
| R-05 | Configurable session/token expiry and revocation | FR-IAM-005 |
| R-06 | V1 uses application-managed authentication; SSO is V1.5 | FR-IAM-006 |
| R-07 | Tenant identity derived from verified authentication and server-side membership, never from a caller-supplied value alone | Security s2, API s1 and s8 |
| R-08 | Fail closed if identity or permission checks are unavailable | Architecture s6, Security |
| R-09 | Audit: login and authentication events; user and role changes | Security s7 |
| R-10 | Onboarding: owner invited, activates account, tenant becomes Active; invitation expiry is a named failure case | Onboarding flows 1 and 2 |
| R-11 | Tests: tenant A cannot reach tenant B; revoked access takes effect within a defined window | Security s9 |
| R-12 | Short-lived access tokens with defined refresh and revocation | Security s2 |
| R-13 | Starter API examples: `POST /auth/login`, `GET/POST /users`, `PATCH /users/{userId}`, `GET/POST /roles` | API s2 (illustrative only) |
| R-14 | Starter schema: `identity.users`, `identity.tenant_users`, `roles`, `permissions`, `user_roles`, `role_permissions` | DATABASE.md |

Explicitly **out of scope** per the documents: enterprise SSO (OIDC/SAML) and MFA (later phases), departments and document-level
access (Enterprise tier, later epics), and the full audit viewer (EPIC-11).

## 2. What EPIC-01 already provides (and what it assumed)

| EPIC-01 item | Effect on EPIC-02 |
|---|---|
| Resource server with a deny-all `JwtDecoder` until a real issuer or key is configured | EPIC-02 replaces this with real token verification |
| Permissions `PLATFORM_TENANT_MANAGE` / `PLATFORM_TENANT_READ` (assumed) | Become rows in `identity.permissions`, granted through a platform role |
| Actor = JWT `sub`, must be a UUID (assumed) | `sub` must equal `identity.users.user_id` |
| `platform.tenants.created_by` / `updated_by` and `governance.audit_logs.actor_user_id` have no FK | A migration must add them. Existing rows (development only) may violate it, so the migration needs a plan (section 5) |
| `AuditRecorder` port; `outcome` SUCCESS, FAILURE, DENIED; nullable `tenant_id` and actor | EPIC-02 reuses it for auth and user events |
| `TenantCreated` event with no consumer; D-02 (manual activation now, automatic on owner activation with EPIC-02); D-09 (tenant self-view deferred to here); D-08 (RLS to be revisited at the first tenant-owned tables) | All land in this epic (decisions A-08, A-17) |
| Angular `AUTH_TOKEN_PROVIDER` hook; every screen currently shows "Sign-in required" | Real login, token handling and permission-aware UI |

## 3. Proposed design (for approval, nothing built)

**Where it lives:** an `identity` module inside the existing Platform Core Service, as `MODULE_INDEX.md` says (few deployables, no
separate auth microservice). The service issues and verifies its own tokens, keeping the OAuth2/OIDC-compatible bearer-token format
so that SSO can be added later without changing the API.

**Tokens.** Short-lived signed access token (JWT, asymmetric signature) carrying only `sub`, issuer, expiry, a token id and the
active tenant id. **Roles and permissions are not read from the token:** they are loaded server-side from the database on each
request, together with the user and membership status. This gives immediate effect for deactivation, role change and tenant
suspension, and avoids trusting stale claims (R-07, R-12). A rotating, single-use refresh token is stored only as a hash and can be
revoked.

**Passwords.** Salted adaptive hash (Argon2id or BCrypt, see A-03); never logged or returned; login responses do not reveal whether
an e-mail exists; throttling and temporary lockout on repeated failures.

**Keys and secrets.** Signing keys come from the environment or a secret manager reference, never from the repository (standards 10
and 11). The local profile uses a key generated outside the repo by a documented script.

### Proposed data model (Phase 2, pending decisions)

| Table | Key points |
|---|---|
| `identity.users` | Starter columns plus `password_hash`, `user_type` (PLATFORM / TENANT), `status` (INVITED, ACTIVE, DEACTIVATED), failed-login counters, `last_login_at`; e-mail stored normalised and unique |
| `identity.tenant_users` | Starter table; membership `status`; tenant-scoped data |
| `identity.roles` | `scope` (PLATFORM or TENANT), nullable `tenant_id` for tenant roles, `code`, `name`, system-defined flag |
| `identity.permissions` | `code`, `description`; seeded by migration (the catalogue is code-owned) |
| `identity.role_permissions`, `identity.user_roles` | As in the starter design; `user_roles` carries `tenant_id` |
| `identity.invitations` | Hashed one-time token, target e-mail, tenant, expiry, status (PENDING, ACCEPTED, REVOKED, EXPIRED), created by |
| `identity.refresh_tokens` | Hashed token, user, tenant, family id, expiry, revoked/rotated markers |
| Migration to add FKs | `created_by`, `updated_by`, `actor_user_id` to `identity.users` |

### Proposed API (illustrative until approved; all under `/api/v1`, standard error contract and trace IDs)

| Endpoint | Purpose |
|---|---|
| `POST /auth/login` | E-mail and password to access token and refresh token |
| `POST /auth/refresh`, `POST /auth/logout` | Rotate or revoke |
| `GET /auth/me` | Current user, active tenant, effective permissions (for the UI; never used for authorisation) |
| `POST /auth/invitations/accept` | Activate account from an invitation token and set a password |
| `GET/POST /users`, `GET/PATCH /users/{userId}` | Tenant-scoped user management (invite, edit, deactivate) |
| `PUT /users/{userId}/roles` | Assign tenant-scoped roles |
| `GET /roles` (and `POST /roles` only if A-05 allows custom roles) | Role catalogue |

Tenant scope on user endpoints comes from the authenticated membership, never from a request parameter.

### Angular (sp3-admin-ui)

Login page, session handling, silent refresh and logout; real `AUTH_TOKEN_PROVIDER`; route guards that hide what the user cannot
do (the server still enforces); permission-denied, session-expired, loading, empty and error states; the existing tenant screens
then run end to end. Platform-operator user and role management screens ("Users & Access"). Customer-facing User Management
belongs to `sp3-customer-studio-ui`, which does not exist yet (decision A-16).

## 4. Dependencies

- **EPIC-01:** done; its assumptions are reconciled here.
- **EPIC-11 (Audit):** EPIC-02 writes through the existing recorder. A failed login has no known actor; the audit table already allows a null actor.
- **EPIC-10 (Subscription):** plan assignment during onboarding stays deferred.
- **Notification/e-mail delivery:** no provider or service is defined anywhere in the documents (A-07).

## 5. Risks

1. Authentication is the highest-risk code in the product; no claim of production readiness without a security review.
2. Adding FKs on populated development tables can fail; plan: validate existing rows first, fail with a clear message.
3. RLS for identity tables conflicts with pre-tenant lookups (login by e-mail) and needs careful design (A-17).
4. Invitation links are secrets; where they are delivered in local development determines whether they leak into logs.
5. Argon2 needs an extra library; BCrypt does not (A-03).
6. Cookie-based refresh needs CSRF protection on the endpoints that read the cookie, while the rest of the API stays stateless (A-14).

## 6. Open decisions (none finalised; recommended option first)

| ID | Decision | Options | Recommendation |
|---|---|---|---|
| A-01 | Authentication implementation (O-002) | (1) Application-managed in Platform Core, own signed JWTs; (2) self-hosted IdP such as Keycloak; (3) managed cloud IdP | (1): FR-IAM-006 says application-managed for V1; keep OIDC-compatible tokens for the SSO path |
| A-02 | Token lifetimes and revocation window (R-05, R-11 leave them undefined) | Access 15 min, refresh 8 h idle and 7 d absolute, all configurable; revocation immediate because permissions and status are read from the database per request | As stated. These numbers are my proposal, not from the documents |
| A-03 | Password hashing and policy | Argon2id (extra dependency) or BCrypt; minimum length 12, no composition rules, deny-list of common passwords; lockout after repeated failures | Argon2id; confirm policy |
| A-04 | Platform administrators vs tenant users | (a) one `users` table with `user_type` and platform-scoped roles; (b) separate tables | (a) |
| A-05 | Role catalogue. The documents give no roles or permission list | Minimal system roles only (platform administrator, tenant owner, tenant administrator, member) with fixed permissions; or also tenant-defined custom roles (`POST /roles`) | System roles only now; custom roles later. **You must confirm the role and permission lists; I will not invent them** |
| A-06 | A user in several tenants (starter schema allows it, e-mail unique globally) | Token carries one active tenant, a switch endpoint re-issues it, membership checked each request; or single tenant per user | One active tenant per token with switching; UI can start with single tenant |
| A-07 | Invitation delivery. No e-mail service is defined | (a) delivery port with an SMTP adapter once you pick a provider, and a local-only adapter that writes the link to a protected local file; (b) show the link once to the inviting admin; (c) choose a provider now | (a) with provider choice deferred. Invitation expiry duration also needed (proposal: 7 days) |
| A-08 | Tenant becomes Active (D-02) | Automatically when the owner activates, recorded with a system actor; or manual | Automatic. "Incomplete configuration" (a failure case in the documents) is undefined; proposal: activation of the owner is the only condition |
| A-09 | Suspended or closed tenant and its users | Block sign-in, API access and refresh for tenant users immediately; platform administrators unaffected | As stated; the documents name tenant suspension as a failure case but not its effect |
| A-10 | Bootstrap of the first platform administrator | One-time command or startup action using credentials supplied through the environment and forced password change; never stored in migrations or the repository | As stated |
| A-11 | Password reset ("forgot password"): in no requirement | Include now (needs e-mail), or administrator-triggered re-invitation only | Administrator-triggered only until e-mail delivery exists |
| A-12 | Login throttling and lockout parameters | Per-account and per-IP limits; lockout window | Configurable, defaults proposed in Phase 2 |
| A-13 | Audit event catalogue for EPIC-02 | login success/failure, logout, refresh reuse detected, invitation created/accepted/revoked, user created/updated/deactivated, role assigned/removed, denied access | As stated; confirm with EPIC-11 naming |
| A-14 | Browser token storage | Access token in memory, refresh token in an HttpOnly, Secure, SameSite cookie with CSRF protection on refresh and logout; or both tokens in JavaScript storage | Cookie for refresh (not readable by scripts). Needs HTTPS outside local development |
| A-15 | MFA and SSO | Out of scope for V1 per the documents | Confirm |
| A-16 | UI scope | Platform admin portal only (login, platform users and roles), customer user management later in `sp3-customer-studio-ui`; or create the customer studio app now | Platform admin portal now; customer app is a separate epic's work. **Tenant self-view (FR-TEN-005, D-09) needs that customer app. Confirm whether it stays deferred** |
| A-17 | Row-level security for identity tables (D-08 asked to revisit here) | Add RLS now with transactional tenant context and tests under the real runtime role; or defer to the first data-heavy epic | Add for tenant-scoped identity tables if you want defence in depth now; login lookups would use a narrowly scoped function. Needs your decision before Phase 2 |
| A-18 | Dependency and version checks | New libraries (JWT signing, Argon2) | I will verify versions before use |

## 7. Implementation plan (starts only after approval)

| Phase | Work | Output |
|---|---|---|
| 2 Database | Migrations V6 onward: identity tables, seed permissions and system roles, invitations, refresh tokens, FKs, grants for the runtime role, optional RLS. Validate on PostgreSQL 16 with behavioural checks | SQL and evidence |
| 3 Backend | Entities, repositories, services, token issuing and verification, permission loading, invitation flow, user and role APIs, replace deny-all decoder, bootstrap command, audit events, OpenAPI. Integration and negative tests | Source and tests |
| 4 Angular | Login, session, interceptor, guards, user and role screens, all UI states, tests | Source and tests |
| 5 Verification | `mvn verify`, `npm test` and build, cross-tenant, token tampering and replay, expired and replayed invitation, brute force, revocation, suspended-tenant tests; report | Evidence and report |

Delivered as patches against your current tree, without touching `application*.properties` unless a setting must change (for
example signing-key configuration, which I will flag first).

## 8. Planned test coverage (indicative)

- Login: success, wrong password, unknown e-mail (same response), disabled user, locked account, suspended or closed tenant.
- Tokens: expired, wrong signature, wrong issuer, tampered claims, refresh reuse detection, logout revocation.
- Authorisation: every endpoint without a token (401), without the permission (403), with a token for another tenant (404 or 403, never data).
- Cross-tenant: a tenant administrator cannot list, read, edit or role-assign users of another tenant, even by guessing IDs or sending another tenant ID.
- Invitations: single-use, expiry, revoke, replay, e-mail mismatch.
- Role change and deactivation take effect on the next request.
- Audit entries for each event, with no secrets or e-mail values in details.
- Existing EPIC-01 tests keep passing with real authentication.
