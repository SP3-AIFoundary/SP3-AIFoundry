import { Routes } from '@angular/router';
import { chatMatcher } from './features/chat/chat.matcher';
import { authGuard, guestGuard, permissionGuard, signedInGuard } from './core/auth/auth.guards';

const KB_READ = ['TENANT_KB_READ', 'TENANT_KB_MANAGE'];
const DOC_READ = ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE'];
const ASSISTANT_MANAGE = ['TENANT_ASSISTANT_MANAGE'];
const ASSISTANT_USE = ['TENANT_ASSISTANT_USE'];
const USER_READ = ['TENANT_USER_READ', 'TENANT_USER_MANAGE'];
const AUDIT_READ = ['TENANT_AUDIT_READ'];
const GOVERNANCE = ['TENANT_GOVERNANCE_READ', 'TENANT_GOVERNANCE_MANAGE'];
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
      {
        path: 'departments',
        title: `Departments - ${TITLE}`,
        canActivate: [permissionGuard(...USER_READ)],
        loadComponent: () => import('./features/access/departments.page').then((m) => m.DepartmentsPage),
      },
      {
        path: 'departments/:id',
        title: `Department - ${TITLE}`,
        canActivate: [permissionGuard(...USER_READ)],
        loadComponent: () => import('./features/access/department-detail.page').then((m) => m.DepartmentDetailPage),
      },
      {
        path: 'assistants',
        title: `Assistants - ${TITLE}`,
        canActivate: [permissionGuard(...ASSISTANT_MANAGE)],
        loadComponent: () => import('./features/assistants/assistant-list.page').then((m) => m.AssistantListPage),
      },
      {
        // must stay before ':id' so "new" is not treated as an identifier
        path: 'assistants/new',
        title: `Create assistant - ${TITLE}`,
        canActivate: [permissionGuard(...ASSISTANT_MANAGE)],
        loadComponent: () => import('./features/assistants/assistant-new.page').then((m) => m.AssistantNewPage),
      },
      {
        path: 'assistants/:id',
        title: `Assistant - ${TITLE}`,
        canActivate: [permissionGuard(...ASSISTANT_MANAGE)],
        loadComponent: () => import('./features/assistants/assistant-detail.page').then((m) => m.AssistantDetailPage),
      },
      {
        // /chat and /chat/:id are one route, so moving between conversations keeps the page (and its list) alive
        matcher: chatMatcher,
        title: `Chat - ${TITLE}`,
        canActivate: [permissionGuard(...ASSISTANT_USE)],
        loadComponent: () => import('./features/chat/chat.page').then((m) => m.ChatPage),
      },
      {
        path: 'try-a-question',
        title: `Try a question - ${TITLE}`,
        canActivate: [permissionGuard('TENANT_KB_MANAGE')],
        loadComponent: () => import('./features/access/retrieval-test.page').then((m) => m.RetrievalTestPage),
      },
      {
        path: 'audit',
        title: `Audit logs - ${TITLE}`,
        canActivate: [permissionGuard(...AUDIT_READ)],
        loadComponent: () => import('./features/audit/audit.page').then((m) => m.AuditPage),
      },
      {
        path: 'governance',
        title: `Retention and legal hold - ${TITLE}`,
        canActivate: [permissionGuard(...GOVERNANCE)],
        loadComponent: () => import('./features/audit/governance.page').then((m) => m.GovernancePage),
      },
      {
        path: 'subscription',
        title: `Your plan - ${TITLE}`,
        canActivate: [permissionGuard('TENANT_SUBSCRIPTION_READ')],
        loadComponent: () => import('./features/subscription/subscription.page').then((m) => m.SubscriptionPage),
      },
      {
        // everyone may open it: members see only their own numbers, the server decides what else is shown
        path: 'usage',
        title: `Usage - ${TITLE}`,
        loadComponent: () => import('./features/subscription/usage.page').then((m) => m.UsagePage),
      },
    ],
  },

  {
    path: '**',
    title: `Page not found - ${TITLE}`,
    loadComponent: () => import('./features/not-found.page').then((m) => m.NotFoundPage),
  },
];
