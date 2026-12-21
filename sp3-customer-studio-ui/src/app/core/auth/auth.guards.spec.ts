import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { apiError, makeLoginResponse } from '../../../testing/helpers';
import { authGuard, guestGuard, permissionGuard, signedInGuard } from './auth.guards';

@Component({ template: '<p id="x">page</p>' })
class Page {}

function setup() {
  TestBed.resetTestingModule();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([
        { path: 'login', component: Page, canActivate: [guestGuard] },
        { path: 'change-password', component: Page, canActivate: [signedInGuard] },
        { path: 'forbidden', component: Page },
        { path: 'knowledge-bases', component: Page, canActivate: [authGuard] },
        { path: 'knowledge-bases/new', component: Page, canActivate: [authGuard, permissionGuard('TENANT_KB_MANAGE')] },
        { path: 'users', component: Page, canActivate: [authGuard, permissionGuard('TENANT_USER_READ')] },
      ]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  return { http: TestBed.inject(HttpTestingController), router: TestBed.inject(Router) };
}

/** Navigates and answers the session-restore request the guards make (the very first navigation restores the session). */
async function go(url: string, restore: 'none' | { user?: object; mustChange?: boolean }): Promise<string> {
  const { http, router } = setup();
  const nav = router.navigateByUrl(url);
  let req: TestRequest | undefined;
  for (let i = 0; i < 50 && !req; i++) {
    req = http.match('/api/v1/auth/refresh')[0];
    if (!req) await new Promise((resolve) => setTimeout(resolve, 0));
  }
  if (!req) throw new Error('The guard did not try to restore the session');
  if (restore === 'none') {
    req.flush(apiError('INVALID_REFRESH_TOKEN'), { status: 401, statusText: 'Unauthorized' });
  } else {
    req.flush(makeLoginResponse({ user: { mustChangePassword: restore.mustChange ?? false, ...(restore.user ?? {}) } }));
  }
  await nav;
  return router.url;
}

describe('route guards', () => {
  it('sends an anonymous visitor to sign in and remembers where they wanted to go', async () => {
    expect(await go('/knowledge-bases', 'none')).toBe('/login?returnUrl=%2Fknowledge-bases');
  });

  it('lets a signed-in tenant user through', async () => {
    expect(await go('/knowledge-bases', {})).toBe('/knowledge-bases');
  });

  it('makes a user who must change the password do that first', async () => {
    expect(await go('/knowledge-bases', { mustChange: true })).toBe('/change-password');
  });

  it('keeps a signed-in user away from the sign-in page', async () => {
    expect(await go('/login', {})).toBe('/knowledge-bases');
    expect(await go('/login', { mustChange: true })).toBe('/change-password');
  });

  it('shows the sign-in page to a visitor without a session', async () => {
    expect(await go('/login', 'none')).toBe('/login');
  });

  it('permits only what the permissions allow', async () => {
    expect(await go('/knowledge-bases/new', {})).toBe('/knowledge-bases/new');
    expect(await go('/users', {})).toBe('/forbidden');
  });
});
