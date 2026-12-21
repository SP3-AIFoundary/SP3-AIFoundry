import { Routes } from '@angular/router';
import { authGuard, guestGuard, permissionGuard, signedInGuard } from './core/auth/auth.guards';

const KB_READ = ['TENANT_KB_READ', 'TENANT_KB_MANAGE'];
const DOC_READ = ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE'];
const TITLE = 'SP3 Customer Studio';

export const routes: Routes = [
  // ---- public pages ----
  {
    path: 'login',
    title: `Sign in - ${TITLE}`,
    canActivate: [guestGuard],
    loadComponent: () => import('./features/auth/login.page').then((m) => m.LoginPage),
  },
  {
    path: 'accept-invitation',
    title: `Set your password - ${TITLE}`,
    loadComponent: () => import('./features/auth/accept-invitation.page').then((m) => m.AcceptInvitationPage),
  },

  // ---- signed in, password change allowed ----
  {
    path: 'change-password',
    title: `Change password - ${TITLE}`,
    canActivate: [signedInGuard],
    loadComponent: () => import('./features/auth/change-password.page').then((m) => m.ChangePasswordPage),
  },

  // ---- signed in, password already changed ----
  {
    path: '',
    canActivate: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'knowledge-bases' },
      {
        path: 'forbidden',
        title: `No permission - ${TITLE}`,
        loadComponent: () => import('./features/auth/forbidden.page').then((m) => m.ForbiddenPage),
      },
      {
        path: 'knowledge-bases',
        title: `Knowledge bases - ${TITLE}`,
        canActivate: [permissionGuard(...KB_READ)],
        loadComponent: () => import('./features/knowledge/kb-list.page').then((m) => m.KbListPage),
      },
      {
        // must stay before ':id' so "new" is not treated as an identifier
        path: 'knowledge-bases/new',
        title: `Create knowledge base - ${TITLE}`,
        canActivate: [permissionGuard('TENANT_KB_MANAGE')],
        loadComponent: () => import('./features/knowledge/kb-form.page').then((m) => m.KbFormPage),
      },
      {
        path: 'knowledge-bases/:id',
        title: `Knowledge base - ${TITLE}`,
        canActivate: [permissionGuard(...KB_READ)],
        loadComponent: () => import('./features/knowledge/kb-detail.page').then((m) => m.KbDetailPage),
      },
      {
        path: 'knowledge-bases/:id/edit',
        title: `Edit knowledge base - ${TITLE}`,
        canActivate: [permissionGuard('TENANT_KB_MANAGE')],
        loadComponent: () => import('./features/knowledge/kb-form.page').then((m) => m.KbFormPage),
      },
      {
        path: 'documents/:id',
        title: `Document - ${TITLE}`,
        canActivate: [permissionGuard(...DOC_READ)],
        loadComponent: () => import('./features/documents/document-detail.page').then((m) => m.DocumentDetailPage),
      },
    ],
  },

  {
    path: '**',
    title: `Page not found - ${TITLE}`,
    loadComponent: () => import('./features/not-found.page').then((m) => m.NotFoundPage),
  },
];
