import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, makeLoginResponse, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { LoginPage } from './login.page';

@Component({ template: '' })
class Stub {}

async function setup(url = '/login') {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([
        { path: 'login', component: LoginPage },
        { path: 'knowledge-bases', component: Stub },
        { path: 'knowledge-bases/:id', component: Stub },
        { path: 'change-password', component: Stub },
      ]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, LoginPage);
  const el = harness.routeNativeElement as HTMLElement;
  const q = <T extends HTMLElement>(sel: string) => el.querySelector<T>(sel) as T;
  return { harness, http, el, q };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

function fill(q: <T extends HTMLElement>(s: string) => T, email = ' ada@sp3.test ', password = 'secret-pass-123'): void {
  setValue(q<HTMLInputElement>('#l-email'), email);
  setValue(q<HTMLInputElement>('#l-password'), password);
}

describe('LoginPage', () => {
  it('blocks an empty submit and sends nothing', async () => {
    const { harness, http, el, q } = await setup();
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/auth/login');
    expect(el.querySelectorAll('.error-text').length).toBe(2);
    expect(q<HTMLInputElement>('#l-email').getAttribute('aria-invalid')).toBe('true');
  });

  it('uses password-manager friendly, non-leaky field settings', async () => {
    const { q } = await setup();
    expect(q<HTMLInputElement>('#l-password').type).toBe('password');
    expect(q<HTMLInputElement>('#l-password').getAttribute('autocomplete')).toBe('current-password');
    expect(q<HTMLInputElement>('#l-email').getAttribute('autocomplete')).toBe('username');
  });

  it('signs in with the trimmed e-mail and opens the knowledge bases', async () => {
    const { harness, http, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    const req = http.expectOne('/api/v1/auth/login');
    expect(req.request.body).toEqual({ email: 'ada@sp3.test', password: 'secret-pass-123' });
    expect(q<HTMLButtonElement>('button[type="submit"]').disabled).toBe(true);
    req.flush(makeLoginResponse());
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/knowledge-bases');
    expect(TestBed.inject(SessionService).user()?.email).toBe('tina@acme.test');
  });

  it('returns to the page the user came from, but never to an external address', async () => {
    const first = await setup('/login?returnUrl=%2Fknowledge-bases%2Fabc');
    fill(first.q);
    first.q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(first.harness);
    first.http.expectOne('/api/v1/auth/login').flush(makeLoginResponse());
    await settle(first.harness);
    expect(TestBed.inject(Router).url).toBe('/knowledge-bases/abc');

    TestBed.resetTestingModule();
    const second = await setup('/login?returnUrl=https%3A%2F%2Fevil.example');
    fill(second.q);
    second.q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(second.harness);
    second.http.expectOne('/api/v1/auth/login').flush(makeLoginResponse());
    await settle(second.harness);
    expect(TestBed.inject(Router).url).toBe('/knowledge-bases');
  });

  it('sends a user with an initial password to the change-password page', async () => {
    const { harness, http, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').flush(makeLoginResponse({ user: { mustChangePassword: true, permissions: [] } }));
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/change-password');
  });

  it('shows one generic message for bad credentials, clears the password and lets the user retry', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').flush(apiError('INVALID_CREDENTIALS'), { status: 401, statusText: 'Unauthorized' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('The e-mail or password is incorrect, or the account is temporarily locked.');
    expect(q<HTMLInputElement>('#l-password').value).toBe('');
    expect(q<HTMLButtonElement>('button[type="submit"]').disabled).toBe(false);
    expect(TestBed.inject(Router).url).toBe('/login');
  });

  it('explains that platform operators sign in elsewhere', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').flush(makeLoginResponse({ user: { userType: 'PLATFORM', tenantId: null } }));
    http.expectOne('/api/v1/auth/logout').flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('This application is for customer users');
  });

  it('explains that choosing between several tenants is not supported yet', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').flush(apiError('TENANT_SELECTION_REQUIRED'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('belongs to several tenants');
  });

  it('reports a server that has no signing key configured', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').flush(apiError('AUTH_NOT_CONFIGURED'), { status: 503, statusText: 'Service Unavailable' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('Sign-in is not configured on this server');
  });

  it('reports a network failure', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/login').error(new ProgressEvent('error'));
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('Check your connection');
  });
});
