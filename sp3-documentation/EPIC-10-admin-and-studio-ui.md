# EPIC-10 screens (Phase 4)

## Admin UI (`sp3-admin-ui`, `features/subscription`)
| Screen | Route | Permission | What it does |
|---|---|---|---|
| Plans | `/plans` | `PLATFORM_PLAN_MANAGE` | List, create, edit, retire and re-activate plans. DEFAULT cannot be retired. Limits are typed as whole numbers; empty means no limit. Retiring a plan that has tenants shows `PLAN_IN_USE` in words. |
| Plan and limits (section of the tenant page) | `/tenants/:id` | `PLATFORM_PLAN_MANAGE` | Shows plan, status, effective limits and which ones are overrides. A tenant without a subscription is shown on DEFAULT; saving creates its subscription. Status Trial, Active or Suspended. Read only for a closed tenant. |
| Usage | `/usage` | `PLATFORM_USAGE_READ` | Totals and a split by tenant, model, day or kind for a period (default this month). Cost per currency; "Unknown" when no price applied; a note when providers sent no token counts. |
The shared `LimitsEditor` component is used by the plan form and the tenant override form; `parseLimitInputs` (pure, tested) turns the typed text into a limit object and reports bad entries per limit.

## Customer Studio (`sp3-customer-studio-ui`, `features/subscription`)
| Screen | Route | Permission | What it does |
|---|---|---|---|
| Your plan | `/subscription` | `TENANT_SUBSCRIPTION_READ` | Plan, status, counting period, every limit with use, a progress bar and a status in words. |
| Usage | `/usage` | any signed-in tenant user | Everyone sees their own use. With `TENANT_USAGE_READ` also the organisation totals and a split by day, person, assistant, model or kind. |
| Limit banner | every page | `TENANT_SUBSCRIPTION_READ` | Appears from 80 % of any limit, at 100 %, and when the subscription is suspended. Refreshes at most once a minute while navigating; cleared on sign-out. Status is always words, never colour alone. |
| Error wording | chat, documents, knowledge bases, assistants | | `QUOTA_EXCEEDED` (names the allowance), `RATE_LIMIT_EXCEEDED`, `SUBSCRIPTION_SUSPENDED`, `USER_LIMIT_REACHED`, `KB_LIMIT_REACHED`, `DOCUMENT_QUOTA_EXCEEDED`, `ASSISTANT_LIMIT_REACHED`; a document that failed indexing shows why. The server's own message text is not shown for these. |
The Studio has no user-management screen, so the user-limit wording is ready but the invite flow (Admin UI, Tenant users section) shows the server's text for `USER_LIMIT_REACHED`.
