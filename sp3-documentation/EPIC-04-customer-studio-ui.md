# EPIC-04 Phase 4: Customer Studio (`sp3-customer-studio-ui`)

Status: written and syntax-checked, **not yet installed, built or tested** (the authoring environment has no npm registry). Evidence comes from your `npm install`, `npm test` and `npm run build`.

New Angular 21 application (standalone, zoneless, signals, Vitest) for people who belong to a tenant. It reuses the tested authentication and shell code of the platform admin portal and adds the Knowledge Bases screens (FR-KB-001/002, decision C-02).

## Run it

```
cd sp3-customer-studio-ui
npm install
npm start          # http://localhost:4201, proxies /api to http://localhost:8080
npm test
npm run build
```

The port is 4201 so it can run next to the admin portal (4200). `package-lock.json` is a copy of the admin portal's (same dependencies); `npm install` may refresh it.

## Screens

| Route | Who | What |
|---|---|---|
| `/login` | everyone | e-mail and password. Platform operators are turned away with a pointer to the admin portal |
| `/accept-invitation`, `/change-password` | invitees / signed in | same flow as the admin portal |
| `/knowledge-bases` | read or manage | list: search by name, Active / Archived / All, paging, URL-driven, all states (loading, empty, filtered-empty, error with retry, denied) |
| `/knowledge-bases/new` | manage | create |
| `/knowledge-bases/:id` | read or manage | details, archive and restore behind a confirmation, "Documents" placeholder |
| `/knowledge-bases/:id/edit` | manage | edit; archived bases show a message instead of a form |

Buttons are hidden by permission for convenience only; the server decides every request. Changes send the version as `If-Match`; a stale version gives a plain message with a "Reload" button. A taken name is shown on the name field.

## Security

- Access token only in memory; refresh token is the HttpOnly cookie (unchanged from EPIC-02). No tenant id is ever sent: the server takes it from the token.
- Only tenant users can sign in here; a platform operator's session is closed again at once.

## Open decisions (new)

| # | Question | Options | Current behaviour |
|---|---|---|---|
| C-13 | Sign-in for a user who belongs to several tenants. The sign-in API answers 409 `TENANT_SELECTION_REQUIRED` **without listing the tenants**, so no picker can be built. Such users also cannot normally exist (inviting an existing e-mail is refused, A-20) | (a) keep as is (b) EPIC-02 change: return the user's tenants (id, name) in that 409 after the password check, then add a picker here | shows "belongs to several tenants, not supported yet" |
| C-14 | Invitation links use one setting (`sp3.identity.invitation-base-url`, default `http://localhost:4200/accept-invitation`), so tenant users are sent to the admin portal's page | (a) per user type setting (EPIC-02 change) (b) one shared accept page | to send tenant invitations to the studio now, start the service with `SP3_IDENTITY_INVITATION_BASE_URL=http://localhost:4201/accept-invitation` |

## Known limitations

- No "unsaved changes" warning when leaving the form.
- Documents are a placeholder; they arrive with EPIC-05.
- Not tested in a real browser or with a screen reader. Keyboard and ARIA patterns follow the admin portal.
- Copied files (auth, shell, shared) are not shared code: a fix in one app must be repeated in the other. A shared library is a possible later clean-up.

## Tests (Vitest)

Adapted from the admin portal: session service, guards, interceptors, return-URL, API problem mapping, sign-in, change password, accept invitation. New: `knowledge.api.spec` (URLs, params, If-Match, errors), `knowledge.text.spec` (validators, wording), `kb-list.page.spec`, `kb-form.page.spec`, `kb-detail.page.spec` (all states, permissions, archive and restore, stale conflicts).
