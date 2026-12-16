# EPIC-02 Admin portal: sign-in and session (slice 4a)

Status: built and tested by the developer (`npm test` and `npm run build` pass, 2026-12-15). See `EPIC-02-completion-report.md`.
Slice 4b (platform screens) is described in `EPIC-02-admin-ui-platform.md`.

## 1. What the user sees

| Route | Access | Purpose |
|---|---|---|
| `/login` | public (signed-in users are sent on) | E-mail and password. Failures read the same for a wrong password, an unknown account and a locked account |
| `/accept-invitation?token=...` | public | Set a password from an invitation link. The token is copied into memory and removed from the address bar at once |
| `/change-password` | signed in | Mandatory for the bootstrap administrator (no permissions until done), optional for everyone else. Ends all sessions, then asks for a fresh sign-in |
| `/forbidden` | signed in | Shown when a page needs a permission the user lacks |
| `/tenants`, `/tenants/new`, `/tenants/:id` | signed in + permission | EPIC-01 screens, now behind guards |

The header shows the user's name, **Change password** and **Sign out**; the **Tenants** link only appears with a tenant permission.
This portal is for platform operators (decision A-16). A tenant user who signs in gets a clear message and the session the server opened is revoked at once.

## 2. How the session works

- The access token (15 minutes) lives **only in memory** (`SessionService`). It is never put in localStorage, sessionStorage, a script-readable cookie, the URL or a log.
- The refresh token is an `HttpOnly; SameSite=Strict` cookie the script cannot read. A page reload starts with no token and restores the session through
  `POST /api/v1/auth/refresh` (with the required `X-Requested-With` header) before any guarded page opens.
- Calls refresh the token shortly before it expires; concurrent calls share one refresh request.
- If the server answers 401 to a signed-in call (token rejected, user deactivated, session revoked), the UI refreshes once and repeats the request; if that fails, the user
  is sent to sign in and returns to the page they were on. The return address is only accepted when it is an in-app path (no open redirect).
- Roles and permissions shown in the UI come from the server and only adapt menus and routes. **Every request is authorised again by the server.**
- The token is attached only to calls to the Platform Core API, never to other origins and never to the public sign-in calls.
- `index.html` sets `Referrer-Policy: no-referrer` so an invitation link cannot leak through a Referer header.

## 3. Run it locally

1. Backend: follow `EPIC-01-setup.md` (database, signing key, bootstrap administrator) and start the service with the `local` profile on port 8080.
2. `cd sp3-admin-ui`, `npm install`, `npm start` (the dev server proxies `/api` to port 8080, so cookies stay same-origin).
3. Open http://localhost:4200, sign in with the bootstrap administrator, change the initial password, sign in again.
4. Invitation links (slice 4b creates them from the UI) are written to `sp3-platform-service/local-invitations/` by the local profile; open the `Link:` URL from a file.

## 4. Tests added (Vitest)

`session.service.spec` (login, tenant-user rejection, restore, expiry refresh, shared refresh, sign-out, password change), `unauthorized.interceptor.spec`
(refresh and repeat once, refusal, second 401, no interference with 403/500, login 401, other origins), `auth.interceptor.spec` (public calls never carry a token),
`auth.guards.spec`, `return-url.spec` (open-redirect cases), and page specs for login, change-password and accept-invitation.

## 5. Known limitations

1. Not built or run yet (see status). Angular template and type errors, if any, will show on the first `npm run build`.
2. No idle-timeout warning: the session simply ends when the refresh token expires (8 hours idle, 7 days absolute, server settings).
3. No multi-tab sign-out synchronisation: signing out in one tab ends the session server-side, the other tab notices on its next call.
4. Tenant users cannot use this portal; the customer applications do not exist yet.
5. Hiding of buttons by permission on the EPIC-01 pages is not done yet (the server refuses what the user may not do); slice 4b adds it where screens are new.
