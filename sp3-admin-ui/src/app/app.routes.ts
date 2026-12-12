import { Routes } from '@angular/router';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'tenants' },
  {
    path: 'tenants',
    title: 'Tenants - SP3 Platform Admin',
    loadComponent: () => import('./features/tenants/tenant-list.page').then((m) => m.TenantListPage),
  },
  {
    // must stay before ':id' so "new" is not treated as an identifier
    path: 'tenants/new',
    title: 'Create tenant - SP3 Platform Admin',
    loadComponent: () => import('./features/tenants/tenant-create.page').then((m) => m.TenantCreatePage),
  },
  {
    path: 'tenants/:id',
    title: 'Tenant details - SP3 Platform Admin',
    loadComponent: () => import('./features/tenants/tenant-detail.page').then((m) => m.TenantDetailPage),
  },
  {
    path: '**',
    title: 'Page not found - SP3 Platform Admin',
    loadComponent: () => import('./features/not-found.page').then((m) => m.NotFoundPage),
  },
];
