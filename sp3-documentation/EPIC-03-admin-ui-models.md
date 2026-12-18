# EPIC-03 Phase 4: platform admin screens for models

Status: written, **not yet executed**. Run `npm test` and `npm run build` in `sp3-admin-ui`.

## Screens
| Route | Screen | Needs (to open) | Needs (to change) |
|---|---|---|---|
| `/model-providers` | Model providers | PLATFORM_MODEL_READ or MANAGE | PLATFORM_MODEL_MANAGE |
| `/models` | Model catalogue | PLATFORM_MODEL_READ or MANAGE | PLATFORM_MODEL_MANAGE |
| Tenant page, "Model access" section | Per-tenant allow-list | PLATFORM_TENANT_MODEL_MANAGE | PLATFORM_TENANT_MODEL_MANAGE, tenant not CLOSED |

The server enforces every permission and rule; the screens mirror them for convenience only.

## Behaviour
- Providers: register, record approval (note optional), set the secret reference, edit resilience settings, activate or disable (with confirmation). Activation is refused by the server without approval or a secret reference, and the screen says which.
- Secret reference: the field accepts the NAME of a secret only. It is cleared the moment it is submitted, is never shown back in an error, and the page shows the stored name (not a value) to operators.
- Catalogue: filter by provider, status, purpose and text; add a model; activate or disable; edit the estimated price (all prices are admin estimates and are labelled so). An embedding model needs its vector size.
- Tenant access: lists enabled and disabled models, enable or disable one, and add an active model for a purpose it supports. A tenant with nothing enabled is told it has no AI access.
- Every list has loading, empty and error states (error shows the trace reference); version conflicts (409) reload the data and say so.

## Not included
- Editing a model's name, limits or notes, and editing a provider's code (immutable). The API supports the model edits; the screen does not yet.
- Showing who approved a provider by name (the API returns an ID only).
- The "test connection" button (needs the adapters slice).
- An operator holding only PLATFORM_TENANT_MODEL_MANAGE can see and change a tenant's list, but the "enable a model" picker stays empty, because the catalogue needs PLATFORM_MODEL_READ. The platform administrator holds both.
- The tenant-facing model list (`GET /api/v1/models`) has no screen: customer UIs do not exist yet.
