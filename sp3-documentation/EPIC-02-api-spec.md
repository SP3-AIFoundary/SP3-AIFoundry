# EPIC-02 API specification

Base path `/api/v1`. JSON. Bearer access token unless stated. Errors: `{code, message, traceId, details[{field,message}]}`.
This file is written by hand from the controllers; a generated OpenAPI file has **not** been exported yet.

## Authentication (`/auth`)

| Method and path | Access | Request | Success | Errors |
|---|---|---|---|---|
| POST `/auth/login` | public | `{email, password, tenantId?}` | 200 `{accessToken, tokenType, expiresIn, mustChangePassword, user}` + HttpOnly refresh cookie | 401 `INVALID_CREDENTIALS` (same for wrong password, unknown, disabled, locked); 409 `TENANT_SELECTION_REQUIRED`; 503 `AUTH_NOT_CONFIGURED` |
| POST `/auth/refresh` | refresh cookie + header `X-Requested-With: XMLHttpRequest` | none | 200 as login | 401 `INVALID_REFRESH_TOKEN`; 403 header missing |
| POST `/auth/logout` | same | none | 204, cookie cleared | |
| GET `/auth/me` | any valid token | | 200 user, tenant, roles, permissions (UI hint only) | 401 |
| POST `/auth/change-password` | any valid token | `{currentPassword, newPassword}` | 204, all sessions ended | 400 `INVALID_CURRENT_PASSWORD` or validation |
| POST `/auth/invitations/accept` | public | `{token, password}` | 204 | 400 `INVITATION_INVALID` (unknown, used, revoked, expired alike) |

`user`: `{userId, email, displayName, userType PLATFORM|TENANT, tenantId, mustChangePassword, roles[], permissions[]}`.

## Tenant scope (tenant comes only from the token)

| Method and path | Permission | Notes |
|---|---|---|
| GET `/users?status&q&page&size` | `TENANT_USER_READ` or `_MANAGE` | page `{items,page,size,totalElements,totalPages}`; size 1..100 |
| GET `/users/{id}` | same | 404 `USER_NOT_FOUND` also for other tenants' users |
| POST `/users` `{email, displayName, roles[]}` | `TENANT_USER_MANAGE` | 201 `{user, invitation{expiresAt, deliveryStatus}}`; 409 `USER_ALREADY_EXISTS` |
| PATCH `/users/{id}` `{status: ACTIVE|DEACTIVATED}` | `TENANT_USER_MANAGE` | 409 `USER_NOT_ACCEPTED`, last-owner and own-account rules |
| PUT `/users/{id}/roles` `{roles[]}` | `TENANT_USER_MANAGE` | replaces the set, at least one, never a platform role |
| POST `/users/{id}/invitation` | `TENANT_USER_MANAGE` | new link, old one stops working |
| GET `/roles` | `TENANT_ROLE_READ` | the four tenant roles with permissions |

## Platform scope

| Method and path | Permission | Notes |
|---|---|---|
| POST `/tenants/{id}/owner-invitation` `{displayName}` | `PLATFORM_TENANT_MANAGE` | to the tenant's owner contact; 409 `TENANT_NOT_INVITABLE`, `OWNER_ALREADY_ACTIVE` |
| GET `/tenants/{id}/users` | `PLATFORM_TENANT_USER_READ` | read only |
| GET `/platform/users` | `PLATFORM_USER_READ` or `_MANAGE` | filters as above |
| POST `/platform/users` `{email, displayName}` | `PLATFORM_USER_MANAGE` | role `PLATFORM_ADMIN` |
| PATCH `/platform/users/{id}` `{status}` | `PLATFORM_USER_MANAGE` | |
| POST `/platform/users/{id}/invitation` | `PLATFORM_USER_MANAGE` | |

`deliveryStatus`: `WRITTEN_TO_LOCAL_FILE` or `NOT_DELIVERED`. The invitation link is never returned. Common errors: 401 no or rejected token, 403 missing permission, 400 validation.
