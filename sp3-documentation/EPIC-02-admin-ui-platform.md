# EPIC-02 Admin portal: platform screens (slice 4b)

Status: built and tested by the developer (`npm test` and `npm run build` pass, 2026-12-15). See `EPIC-02-completion-report.md`.

## 1. Screens

| Where | Needs permission | What it does |
|---|---|---|
| Tenant page, section **Users** | `PLATFORM_TENANT_USER_READ` (section is absent without it) | Paged, read-only list of the tenant's users: name, e-mail, roles, status, last sign-in |
| Tenant page, **Invite the owner** | additionally `PLATFORM_TENANT_MANAGE`, tenant Pending or Active | Sends the owner invitation to the tenant's owner contact e-mail. Sending again replaces the earlier link |
| `/platform-users` (nav link **Operators**) | `PLATFORM_USER_READ` or `PLATFORM_USER_MANAGE` | List with status filter and search, paged |
| `/platform-users`, **Invite an operator** | `PLATFORM_USER_MANAGE` | E-mail and name; the person receives a one-time link |
| `/platform-users`, row actions | `PLATFORM_USER_MANAGE` | Deactivate / Reactivate (two-step inline confirmation), **Send invitation again** for invited operators. No actions on your own row |

Permissions only adapt the UI. The server authorises every call again.

## 2. Wording about delivery

The API never returns the invitation link, and neither does the UI. After an invitation the user sees what actually happened:

- `WRITTEN_TO_LOCAL_FILE`: "Development mode: no e-mail was sent. The invitation link was written to the invitations folder of the server."
- `NOT_DELIVERED`: "The invitation was created but could not be delivered, because no delivery channel is configured."

Until an e-mail sender exists (open item) invitations are only usable by whoever can read the server's invitation folder.

## 3. Files

New: `features/identity/{identity.models, identity.text, identity.api, tenant-users.panel, platform-users.page}` with specs for the api, the panel and the page.
Changed: `tenant-detail.page.html/.ts` (panel added), `app.routes.ts` (route), `app.html` (nav link), `styles.css` (`.subsection`, `.inline-form`, badges INVITED / DEACTIVATED).

## 4. Limitations

- The tenant administrator screens (users, roles) are not built: the customer UI does not exist. The platform administrator sees tenant users read-only.
- The users panel and operator list do not show a role editor; platform operators all hold PLATFORM_ADMIN.
- Reactivating a never-accepted account sets it to Active as the API defines; review once an e-mail sender exists.
- The EPIC-01 tenant screens still show their buttons regardless of permission (the server refuses).
- No multi-tab sign-out sync, no idle-timeout warning.
