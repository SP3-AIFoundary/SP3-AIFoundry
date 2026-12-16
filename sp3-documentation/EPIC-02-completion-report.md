# EPIC-02 Authentication and RBAC: completion report

Date: 2026-12-15. Status: **EPIC-02 complete on its own scope. Backend and frontend verified on the developer's machine. Not production-ready (section 7):
no security review, no browser end-to-end run, no e-mail delivery.**

## 1. Evidence

| Item | Result | Source |
|---|---|---|
| Migrations V6 to V10 on PostgreSQL 16 | 77 SQL-level checks passed | Authoring sandbox (PostgreSQL 16.15) |
| Backend `mvn clean verify` | **BUILD SUCCESS** (2026-12-15 17:36 IST) | Developer's output |
| Integration tests | 87 in `IdentitySchemaMigrationIT` 13, `TenantSchemaMigrationIT` 13, `TenantApiIT` 28, `AuthApiIT` 16, `UserManagementApiIT` 17. First run: 86 passed, 1 error; after `phase3b-fix1` the build is green. The summary line with the count was not provided; BUILD SUCCESS means no failure or error | Developer's output |
| Backend unit tests | `PasswordServiceTest`, `SigningKeyLoaderTest`, `TokenHasherTest`, `LocalFileInvitationSenderTest`, EPIC-01 unit tests: part of the same green build | Developer's output |
| Angular unit tests | **143 passed in 17 files** (118 after slice 4a; 25 added by 4b) | Developer's `npm test` output |
| `npm run build` | Succeeded; platform operators page is its own lazy chunk (13.8 kB) | Developer's output |
| Real browser run against the API, accessibility audit, OpenAPI export, load test, dependency scan, penetration test | **Not done** | |

### Defects found by verification (and fixed)

| # | Defect | Found by | Fix |
|---|---|---|---|
| 1 | Acceptance test read `identity.tenant_users` as the runtime role, which row-level security hides (the test, not the product, was wrong) | `AuthApiIT.acceptInvitationActivatesOwnerAndTenant` | Test reads through the schema owner connection (`phase3b-fix1`) |
| 2 | **Owner invitation form was bound to `(ngSubmit)` without a form directive: the invitation was never sent and a real browser would have reloaded the page** | `TenantUsersPanel` specs (3 failures) | `(submit)` with `preventDefault` (`phase4b-fix1`) |
| 3 | First 3a patch did not apply (docker-java comments in `pom.xml`, CRLF in `TenantApiIT`) | Developer's `git apply` | Patch rebuilt against the developer's tree |

## 2. Requirement-to-implementation mapping

| Req | Implementation | Verified by |
|---|---|---|
| R-01 Authenticate before access | `AuthController`, `AuthService`, own RS256 JWT, resource server on every API | `AuthApiIT` (login, 401 without token) |
| R-02 Tenant-scoped roles and permissions | `V6`, `V9`; five system roles, 8 permissions; scope guards in the database | `IdentitySchemaMigrationIT`; `UserManagementApiIT` |
| R-03 Manage users (invite, activate, deactivate) | `TenantUserService`, `/users` endpoints; platform side `/platform/users` | `UserManagementApiIT` |
| R-04 Authorise every protected request | Permissions loaded from the database per request (`IdentityJwtConverter`); method security | `AuthApiIT`, `UserManagementApiIT`, `TenantApiIT` 401 and 403 cases |
| R-05 Expiry and revocation | Access 15 min, refresh 8 h idle and 7 d absolute, rotation, reuse detection, logout, password change ends sessions | `AuthApiIT` |
| R-06 Application-managed authentication | Decision A-01 | n/a |
| R-07 Tenant never from the caller alone | Tenant only from the verified token and membership; no tenant parameter on tenant endpoints | `UserManagementApiIT` cross-tenant tests |
| R-08 Fail closed | No key: deny-all decoder and 503 `AUTH_NOT_CONFIGURED` | `AuthApiIT`, `SigningKeyLoaderTest` |
| R-09 Audit | 19 auth and user events, no e-mail, password or token values | `AuthApiIT`, `UserManagementApiIT` audit assertions |
| R-10 Owner onboarding | Owner invitation, acceptance, tenant becomes ACTIVE | `AuthApiIT.acceptInvitationActivatesOwnerAndTenant` |
| R-11 Cross-tenant and revocation | Row-level security (V10), per-request permission reload | `UserManagementApiIT`, `IdentitySchemaMigrationIT` |
| R-12 Short-lived tokens with refresh | As R-05 | `AuthApiIT` |
| R-13 API examples | Section 3 and `EPIC-02-api-spec.md` | |
| R-14 Starter schema | `V6`, `V7`, `V8`, `V9`, `V10` | `IdentitySchemaMigrationIT` |
| Angular sign-in, session, guards | `core/auth`, `features/auth` | 118 tests (4a) |
| Angular platform screens | `features/identity` | 25 tests (4b) |

Deliberately **not implemented**: SSO and MFA (A-15), self-service password reset (A-11), tenant-defined roles (A-05), customer-facing user management and tenant
self-view (A-16, the customer UI does not exist), e-mail delivery (A-07), audit viewer (EPIC-11).

## 3. API summary

Full contract: `EPIC-02-api-spec.md`. Public: `POST /auth/login`, `POST /auth/invitations/accept`. Cookie plus CSRF header: `POST /auth/refresh`, `POST /auth/logout`.
Any token: `GET /auth/me`, `POST /auth/change-password`. Tenant scope (`TENANT_USER_*`, `TENANT_ROLE_READ`): `/users`, `/users/{id}`, `/users/{id}/roles`,
`/users/{id}/invitation`, `/roles`. Platform scope: `/tenants/{id}/owner-invitation`, `/tenants/{id}/users`, `/platform/users` (+ `/{id}`, `/{id}/invitation`).

## 4. Setup

`EPIC-01-setup.md` (extended): database roles, signing key (`SP3_JWT_PRIVATE_KEY_FILE`), bootstrap administrator, `local` profile, `mvn verify` and `npm` commands.
Local invitation links are written to `local-invitations/` (git-ignored; delete after testing).

## 5. Decisions

A-01 to A-18 approved (all recommended defaults, role list supplied by the owner). **A-19 to A-22 are in force as proposed defaults and still need your confirmation:**

| ID | Question | Default in force |
|---|---|---|
| A-19 | Owner and admin powers | Only an owner grants, removes or changes the owner role; nobody changes their own roles or status; at least one role per user; last active owner / platform admin protected |
| A-20 | Inviting an e-mail that already has an account | Refused with 409 `USER_ALREADY_EXISTS` (reveals the address is registered; a consent flow is needed for multi-tenant users) |
| A-21 | Tenant admins editing display names | Not allowed |
| A-22 | Who may invite which roles | Any manager may grant any role except owner |

Documented deviation from A-08: the tenant is activated with **the owner as the audit actor**, not a separate system actor, because `tenants.updated_by` is a foreign key to a real user.

## 6. Security findings to act on

1. **Hardcoded database passwords in your `application.properties`** (defaults for `spring.datasource` and the migrator, for example a personal password) break the no-hardcoded-credentials standard.
   I did not change the file. Remove the defaults, supply `SP3_DB_PASSWORD` and `SP3_MIGRATOR_PASSWORD` from the environment, and **rotate that password** because it is in version history.
2. The bootstrap administrator variables must be removed from the environment after the first start.
3. Invitation files in `local-invitations/` contain live links.

## 7. Known limitations

1. No per-IP rate limiting (per-account lockout only); the password deny list is small and not a breached-password service.
2. No e-mail provider: invitations are only written to a local file or not delivered. No self-service password reset.
3. A user can join one tenant by invitation (A-20); sign-in for multi-tenant users returns 409 `TENANT_SELECTION_REQUIRED` without listing the tenants; no tenant switch.
4. No signing-key rotation (changing the key signs everyone out); no refresh-token purge job.
5. Display names and e-mail cannot be edited after invitation.
6. UI: no idle-timeout warning, no multi-tab sign-out sync, EPIC-01 tenant screens do not hide buttons by permission (the server refuses), tenant administrator screens deferred (A-16).
7. Members and reviewers hold no permissions until the features they use exist.
8. Not done: real-browser end-to-end run, accessibility audit, OpenAPI export, load and failure tests, dependency scan, penetration test, independent security review of the authentication code.
   **Authentication is the highest-risk code in the product; do not treat it as production-ready before a security review.**

## 8. Next steps (suggested)

1. Confirm or change A-19 to A-22.
2. Fix finding 6.1.
3. Run the portal against the API in a browser (start with the bootstrap administrator) and report anything that differs from the docs.
4. Generate the OpenAPI export from the `local` profile (`springdoc.api-docs.enabled=true` there) and commit it with the API spec.
5. Choose an e-mail provider, so invitations can be delivered; then revisit A-11 and A-20.

## Appendix: file list

### Backend main (`sp3-platform-service/src/main/java/com/sp3/foundry/platform/identity`)

- identity/IdentityProperties.java
- identity/TokenHasher.java
- identity/admin/AdminDtos.java
- identity/admin/AdminSupport.java
- identity/admin/CallerContext.java
- identity/admin/IdentityPermissions.java
- identity/admin/PlatformAdminController.java
- identity/admin/PlatformAdminService.java
- identity/admin/TenantUserController.java
- identity/admin/TenantUserService.java
- identity/auth/AccessContext.java
- identity/auth/AuthController.java
- identity/auth/AuthDtos.java
- identity/auth/AuthService.java
- identity/auth/IdentityJwtConverter.java
- identity/auth/IdentityReadService.java
- identity/bootstrap/BootstrapAdminRunner.java
- identity/data/AccessRepository.java
- identity/data/Db.java
- identity/data/InvitationRepository.java
- identity/data/MembershipRepository.java
- identity/data/RefreshTokenRepository.java
- identity/data/RlsContext.java
- identity/data/UserRepository.java
- identity/data/UserRow.java
- identity/invitation/InvitationSender.java
- identity/invitation/InvitationSenderConfig.java
- identity/invitation/InvitationService.java
- identity/invitation/LocalFileInvitationSender.java
- identity/jwt/AccessTokenService.java
- identity/jwt/IdentityKeyCondition.java
- identity/jwt/JwtConfig.java
- identity/jwt/SigningKeyLoader.java
- identity/password/PasswordService.java

Also changed in the backend: `security/SecurityConfig`, `security/NoJwtConfiguredCondition`, `tenant/TenantService` (owner activation), `common/ApiException`, `pom.xml` (bouncycastle), `application-local.properties`, `.gitignore`.

### Migrations

- V6__identity_users_roles.sql
- V7__identity_invitations_and_refresh_tokens.sql
- V8__identity_actor_foreign_keys.sql
- V9__seed_identity_roles_and_permissions.sql
- V10__identity_grants_and_row_level_security.sql

### Backend tests

- IdentitySchemaMigrationIT.java
- TenantSchemaMigrationIT.java
- AuthApiIT.java
- LocalFileInvitationSenderTest.java
- PasswordServiceTest.java
- SigningKeyLoaderTest.java
- TokenHasherTest.java
- UserManagementApiIT.java

Changed: `tenant/TenantApiIT`, `tenant/*` (real actor user).

### Angular (`sp3-admin-ui/src/app`)

- core/auth/auth-token.provider.ts
- core/auth/auth-urls.ts
- core/auth/auth.guards.spec.ts
- core/auth/auth.guards.ts
- core/auth/auth.interceptor.spec.ts
- core/auth/auth.interceptor.ts
- core/auth/auth.models.ts
- core/auth/invitation.api.ts
- core/auth/return-url.spec.ts
- core/auth/return-url.ts
- core/auth/session.service.spec.ts
- core/auth/session.service.ts
- core/auth/unauthorized.interceptor.spec.ts
- core/auth/unauthorized.interceptor.ts
- features/auth/accept-invitation.page.html
- features/auth/accept-invitation.page.spec.ts
- features/auth/accept-invitation.page.ts
- features/auth/change-password.page.html
- features/auth/change-password.page.spec.ts
- features/auth/change-password.page.ts
- features/auth/forbidden.page.ts
- features/auth/login.page.html
- features/auth/login.page.spec.ts
- features/auth/login.page.ts
- features/identity/identity.api.spec.ts
- features/identity/identity.api.ts
- features/identity/identity.models.ts
- features/identity/identity.text.ts
- features/identity/platform-users.page.html
- features/identity/platform-users.page.spec.ts
- features/identity/platform-users.page.ts
- features/identity/tenant-users.panel.html
- features/identity/tenant-users.panel.spec.ts
- features/identity/tenant-users.panel.ts

Changed: `app.config.ts`, `app.routes.ts`, `app.ts`, `app.html`, `core/auth/auth.interceptor.ts` (public auth calls), `features/tenants/tenant-detail.page.{ts,html}`, `features/not-found.page.ts`, `index.html`, `styles.css`, `testing/helpers.ts`.

### Documentation

- EPIC-02-admin-ui-auth.md
- EPIC-02-admin-ui-platform.md
- EPIC-02-analysis-and-plan.md
- EPIC-02-backend-auth.md
- EPIC-02-decisions-and-database.md
- EPIC-02-user-management.md
