# EPIC-01 Angular UI (Phase 4)

Project: `sp3-admin-ui/` (Angular 21, standalone components, signals, zoneless, reactive forms, Vitest).
Angular 20 and older are out of support (checked 2026-12-10 on angular.dev); 21 and 22 are supported. The code uses only APIs
available in both 21 and 22. Versions in `package.json` are unverified (no registry access when written).

## Screens and routes

| Route | Screen | Backend calls |
|---|---|---|
| `/tenants` | List with search, status filter, created-date range, sortable columns, pagination | `GET /api/v1/tenants` |
| `/tenants/new` | Create tenant form | `POST /api/v1/tenants` |
| `/tenants/:id` | Details, lifecycle status actions (dialog with reason), edit details | `GET`, `PATCH /{id}`, `PATCH /{id}/status` |
| `**` | Page not found | none |

No backend data is hardcoded. List state (page, size, sort, filters) lives in the URL, so refresh, back and shared links work;
invalid or hand-edited values are ignored.

## Behaviour that mirrors the API

- Status buttons come from the server's `allowedTransitions`; the UI does not duplicate the lifecycle matrix.
- The only mirrored rules are field validation (slug pattern and length, e-mail shape, maximum lengths) and "reason required
  for SUSPENDED and CLOSED" (decision D-10). These give fast feedback; the server remains authoritative and its errors are always shown.
- Updates send the tenant's `version` as `If-Match`. On a conflict the page offers "Reload tenant".
- The slug is shown as read-only after creation. Closing a tenant shows an "cannot be undone" warning.
- Status is always shown as text (badge label), never by colour alone. The same enum values come from the API.

## UI states (all implemented)

| State | List | Create | Detail |
|---|---|---|---|
| Loading | skeleton, `aria-busy` | submit button disabled and relabelled | skeleton |
| Empty | "No tenants yet" / "No tenants match your filters" with clear action | n/a | n/a |
| Success | table and pager | notice, then opens the new tenant | notice after save or status change |
| Validation | invalid URL parameters ignored | inline field errors; server errors mapped to fields | inline field errors; reason error in dialog |
| Permission denied (401/403) | state message | banner | state message, banner, or dialog banner |
| Error and retry | message, trace reference, "Try again" | banner, form data kept, resubmit | message with "Try again" or "Reload tenant" |
| Not found | n/a | n/a | "Tenant not found" |

## Authentication (EPIC-02 integration point)

- The UI contains **no login and no stored credentials**. `AUTH_TOKEN_PROVIDER` (core/auth) is the only integration point;
  EPIC-02 supplies an implementation (for example an OIDC client). The default provides no token.
- `authInterceptor` attaches `Authorization: Bearer ...` to calls to the API base path only, never to other origins.
- Until EPIC-02 exists the backend rejects every call with 401, so **the UI will show "Sign-in required" on every screen.**
  This is intended behaviour, not a defect.
- The UI cannot know the user's permissions in advance, so buttons are not hidden by role; the server's 403 is shown instead.
  Role-aware hiding needs a permissions claim or endpoint from EPIC-02.
- The API base path is `/api/v1` (same origin). The dev server proxies `/api` to `http://localhost:8080` (`proxy.conf.json`, dev only).
  No secrets exist in any frontend file.

## Accessibility and responsiveness

Skip link; focus moves to the main region after navigation; every input has a visible label and hint; errors are linked with
`aria-describedby`, flagged with `aria-invalid`, and focus moves to the first invalid field; table headers use `aria-sort`;
results and notices are announced through `aria-live` regions; the status dialog is a native `<dialog>` (focus trap and Escape built in);
visible focus rings; light and dark colour schemes; reduced-motion respected; layout works down to phone width (table scrolls horizontally).
These are design measures; **no automated or manual accessibility audit has been run.**

## Tests written (Vitest, `ng test`)

API client (URLs, params, If-Match, error conversion), error classification and wording, auth interceptor, validation patterns and
status helpers, and component tests with mocked HTTP for the list (loading, empty, filtered-empty, 401, 403, 500 with retry, network error,
sort, paging, filter), create (validation, success, duplicate slug, server field errors, 403, 500) and detail (allowed transitions only, closed tenant,
not found, activate, reason required, cancel, version conflict, invalid transition, 403, partial save with If-Match, no-change save, validation).

## Verification status (honest)

| Item | Status |
|---|---|
| Syntax check of all TypeScript with `tsc` 6.0.3 | Done: no syntax errors. Type-checking against Angular **not possible** here (packages not installable). |
| Regex and date helpers sanity-checked in Node | Done |
| `npm install`, `ng build`, `ng test` | **NOT RUN** (no registry access) |
| Templates compiled (strictTemplates) | **NOT RUN** |
| Real browser check, end-to-end against the API, accessibility audit | **NOT DONE** |

If a CLI-version mismatch breaks the config files (`angular.json`, tsconfig, unit-test builder options), generate a fresh project with
`ng new` (zoneless, CSS, Vitest) and copy `src/app`, `src/testing`, `src/styles.css`, `src/index.html` and `proxy.conf.json` over it.
The application source does not depend on the config files.

## Known limitations

- No sign-in until EPIC-02 (see above). No owner invitation or plan assignment: the create form says so.
- Creator and updater are shown as user IDs because there is no user directory yet.
- No audit-log view (EPIC-11). No tenant-settings screen (no API by decision D-05).
- Search is debounced 300 ms and runs on name and slug only (API behaviour).
