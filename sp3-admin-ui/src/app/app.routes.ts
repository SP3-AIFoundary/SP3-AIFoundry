import { Routes } from '@angular/router';
import { authGuard, guestGuard, permissionGuard, signedInGuard } from './core/auth/auth.guards';

const TENANT_READ = ['PLATFORM_TENANT_READ', 'PLATFORM_TENANT_MANAGE'];
const PLATFORM_USERS = ['PLATFORM_USER_READ', 'PLATFORM_USER_MANAGE'];
const PLATFORM_MODELS = ['PLATFORM_MODEL_READ', 'PLATFORM_MODEL_MANAGE'];
const PLATFORM_PLANS = ['PLATFORM_PLAN_MANAGE'];
const PLATFORM_USAGE = ['PLATFORM_USAGE_READ'];
const PLATFORM_AUDIT = ['PLATFORM_AUDIT_READ'];
const PLATFORM_GOVERNANCE = ['PLATFORM_GOVERNANCE_MANAGE', 'PLATFORM_AUDIT_READ'];

export const routes: Routes = [
  // ---- public pages ----
  {
    path: 'login',
    title: 'Sign in - SP3 Platform Admin',
    canActivate: [guestGuard],
    loadComponent: () => import('./features/auth/login.page').then((m) => m.LoginPage),
  },
  {
    path: 'accept-invitation',
    title: 'Set your password - SP3 Platform Admin',
    loadComponent: () => import('./features/auth/accept-invitation.page').then((m) => m.AcceptInvitationPage),
  },

  // ---- signed in, password change allowed ----
  {
    path: 'change-password',
    title: 'Change password - SP3 Platform Admin',
    canActivate: [signedInGuard],
    loadComponent: () => import('./features/auth/change-password.page').then((m) => m.ChangePasswordPage),
  },

  // ---- signed in, password already changed ----
  {
    path: '',
    canActivate: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'tenants' },
      {
        path: 'forbidden',
        title: 'No permission - SP3 Platform Admin',
        loadComponent: () => import('./features/auth/forbidden.page').then((m) => m.ForbiddenPage),
      },
      {
        path: 'tenants',
        title: 'Tenants - SP3 Platform Admin',
        canActivate: [permissionGuard(...TENANT_READ)],
        loadComponent: () => import('./features/tenants/tenant-list.page').then((m) => m.TenantListPage),
      },
      {
        // must stay before ':id' so "new" is not treated as an identifier
        path: 'tenants/new',
        title: 'Create tenant - SP3 Platform Admin',
        canActivate: [permissionGuard('PLATFORM_TENANT_MANAGE')],
        loadComponent: () => import('./features/tenants/tenant-create.page').then((m) => m.TenantCreatePage),
      },
      {
        path: 'tenants/:id',
        title: 'Tenant details - SP3 Platform Admin',
        canActivate: [permissionGuard(...TENANT_READ)],
        loadComponent: () => import('./features/tenants/tenant-detail.page').then((m) => m.TenantDetailPage),
      },
      {
        path: 'platform-users',
        title: 'Platform operators - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_USERS)],
        loadComponent: () => import('./features/identity/platform-users.page').then((m) => m.PlatformUsersPage),
      },
      {
        path: 'model-providers',
        title: 'Model providers - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_MODELS)],
        loadComponent: () => import('./features/models/model-providers.page').then((m) => m.ModelProvidersPage),
      },
      {
        path: 'models',
        title: 'Model catalogue - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_MODELS)],
        loadComponent: () => import('./features/models/model-catalogue.page').then((m) => m.ModelCataloguePage),
      },
      {
        path: 'plans',
        title: 'Plans - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_PLANS)],
        loadComponent: () => import('./features/subscription/plans.page').then((m) => m.PlansPage),
      },
      {
        path: 'usage',
        title: 'Usage - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_USAGE)],
        loadComponent: () => import('./features/subscription/platform-usage.page').then((m) => m.PlatformUsagePage),
      },
      {
        path: 'audit',
        title: 'Audit trail - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_AUDIT)],
        loadComponent: () => import('./features/audit/audit.page').then((m) => m.AuditPage),
      },
      {
        path: 'retention',
        title: 'Retention bounds - SP3 Platform Admin',
        canActivate: [permissionGuard(...PLATFORM_GOVERNANCE)],
        loadComponent: () => import('./features/audit/governance.page').then((m) => m.GovernancePage),
      },
    ],
  },

  {
    path: '**',
    title: 'Page not found - SP3 Platform Admin',
    loadComponent: () => import('./features/not-found.page').then((m) => m.NotFoundPage),
  },
];
