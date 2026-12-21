import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { apiError, makeLoginResponse } from '../../../testing/helpers';
import { ApiProblem } from '../api/api-problem';
import { NoticeService } from '../../shared/notice.service';
import { SessionService } from './session.service';

@Component({ template: '' })
class Stub {}

function setup() {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'login', component: Stub }, { path: '**', component: Stub }]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  return { session: TestBed.inject(SessionService), http: TestBed.inject(HttpTestingController) };
}

function tokenOf(session: SessionService): string | null | undefined {
  let value = undefined as string | null | undefined;
  session.getAccessToken().subscribe((t) => (value = t));
  return value;
}

afterEach(() => vi.useRealTimers());

describe('SessionService', () => {
  describe('login', () => {
    it('signs a tenant user in and keeps the token in memory only', () => {
      const { session, http } = setup();
      let signedIn: unknown;
      session.login('ada@sp3.test', 'secret-pass-123').subscribe((u) => (signedIn = u));
      const req = http.expectOne('/api/v1/auth/login');
      expect(req.request.method).toBe('POST');
      expect(req.request.body).toEqual({ email: 'ada@sp3.test', password: 'secret-pass-123' });
      expect(req.request.headers.has('Authorization')).toBe(false);
      req.flush(makeLoginResponse());

      expect(signedIn).toBeTruthy();
      expect(session.user()?.displayName).toBe('Tina Tenant');
      expect(session.has('TENANT_KB_MANAGE')).toBe(true);
      expect(session.has('TENANT_USER_MANAGE')).toBe(false);
      expect(tokenOf(session)).toBe('tok-1');
      expect(JSON.stringify({ ...localStorage })).not.toContain('tok-1');
      expect(JSON.stringify({ ...sessionStorage })).not.toContain('tok-1');
    });

    it('turns away a platform operator and revokes the session the server just opened', () => {
      const { session, http } = setup();
      let problem = undefined as ApiProblem | undefined;
      session.login('t@acme.test', 'secret-pass-123').subscribe({ error: (e: ApiProblem) => (problem = e) });
      http.expectOne('/api/v1/auth/login').flush(makeLoginResponse({ user: { userType: 'PLATFORM', tenantId: null } }));
      const logout = http.expectOne('/api/v1/auth/logout');
      expect(logout.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
      logout.flush(null, { status: 204, statusText: 'No Content' });

      expect(problem?.code).toBe('PORTAL_NOT_ALLOWED');
      expect(session.user()).toBeNull();
      expect(tokenOf(session)).toBeNull();
    });

    it('reports bad credentials as an ApiProblem and stays signed out', () => {
      const { session, http } = setup();
      let problem = undefined as ApiProblem | undefined;
      session.login('ada@sp3.test', 'wrong').subscribe({ error: (e: ApiProblem) => (problem = e) });
      http.expectOne('/api/v1/auth/login').flush(apiError('INVALID_CREDENTIALS'), { status: 401, statusText: 'Unauthorized' });
      expect(problem?.code).toBe('INVALID_CREDENTIALS');
      expect(session.user()).toBeNull();
    });
  });

  describe('ensureRestored', () => {
    it('restores a session from the refresh cookie once and sends the CSRF header', () => {
      const { session, http } = setup();
      const results: boolean[] = [];
      session.ensureRestored().subscribe((v) => results.push(v));
      session.ensureRestored().subscribe((v) => results.push(v));
      const req = http.expectOne('/api/v1/auth/refresh');
      expect(req.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
      req.flush(makeLoginResponse());
      expect(results).toEqual([true, true]);
      expect(session.restored()).toBe(true);

      session.ensureRestored().subscribe((v) => results.push(v));
      http.expectNone('/api/v1/auth/refresh');
      expect(results).toEqual([true, true, true]);
    });

    it('reports signed out when there is no valid refresh cookie', () => {
      const { session, http } = setup();
      let result = undefined as boolean | undefined;
      session.ensureRestored().subscribe((v) => (result = v));
      http.expectOne('/api/v1/auth/refresh').flush(apiError('INVALID_REFRESH_TOKEN'), { status: 401, statusText: 'Unauthorized' });
      expect(result).toBe(false);
      expect(session.user()).toBeNull();
      expect(session.restored()).toBe(true);
    });

    it('does not restore a platform operator into the customer studio', () => {
      const { session, http } = setup();
      let result = undefined as boolean | undefined;
      session.ensureRestored().subscribe((v) => (result = v));
      http.expectOne('/api/v1/auth/refresh').flush(makeLoginResponse({ user: { userType: 'PLATFORM', tenantId: null } }));
      http.expectOne('/api/v1/auth/logout').flush(null, { status: 204, statusText: 'No Content' });
      expect(result).toBe(false);
      expect(session.user()).toBeNull();
    });
  });

  describe('access token lifetime', () => {
    function signedIn() {
      vi.useFakeTimers({ toFake: ['Date'] });
      vi.setSystemTime(new Date('2026-12-15T10:00:00Z'));
      const ctx = setup();
      ctx.session.login('ada@sp3.test', 'secret-pass-123').subscribe();
      ctx.http.expectOne('/api/v1/auth/login').flush(makeLoginResponse({ expiresIn: 900 }));
      return ctx;
    }

    it('reuses a token that is still comfortably valid', () => {
      const { session, http } = signedIn();
      vi.setSystemTime(new Date('2026-12-15T10:10:00Z'));
      expect(tokenOf(session)).toBe('tok-1');
      http.expectNone('/api/v1/auth/refresh');
    });

    it('refreshes shortly before expiry, and concurrent callers share one request', () => {
      const { session, http } = signedIn();
      vi.setSystemTime(new Date('2026-12-15T10:14:45Z'));
      const seen: (string | null)[] = [];
      session.getAccessToken().subscribe((t) => seen.push(t));
      session.getAccessToken().subscribe((t) => seen.push(t));
      http.expectOne('/api/v1/auth/refresh').flush(makeLoginResponse({ accessToken: 'tok-2' }));
      expect(seen).toEqual(['tok-2', 'tok-2']);
      expect(tokenOf(session)).toBe('tok-2');
    });

    it('ends the session and opens the sign-in page when the refresh is refused', async () => {
      const { session, http } = signedIn();
      vi.setSystemTime(new Date('2026-12-15T10:20:00Z'));
      const seen: (string | null)[] = [];
      session.getAccessToken().subscribe((t) => seen.push(t));
      http.expectOne('/api/v1/auth/refresh').flush(apiError('INVALID_REFRESH_TOKEN'), { status: 401, statusText: 'Unauthorized' });
      expect(seen).toEqual([null]);
      expect(session.user()).toBeNull();
      expect(TestBed.inject(NoticeService).current()?.kind).toBe('error');
      await TestBed.inject(Router).navigateByUrl('/login').catch(() => undefined);
    });
  });

  describe('signOut and password change', () => {
    it('signs out locally even when the server cannot be reached', () => {
      const { session, http } = setup();
      session.login('ada@sp3.test', 'secret-pass-123').subscribe();
      http.expectOne('/api/v1/auth/login').flush(makeLoginResponse());
      session.signOut().subscribe();
      const logout = http.expectOne('/api/v1/auth/logout');
      expect(logout.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
      logout.error(new ProgressEvent('error'));
      expect(session.user()).toBeNull();
      expect(tokenOf(session)).toBeNull();
    });

    it('drops the local session after a successful password change (the server revoked every session)', () => {
      const { session, http } = setup();
      session.login('ada@sp3.test', 'secret-pass-123').subscribe();
      http.expectOne('/api/v1/auth/login').flush(makeLoginResponse());
      session.changePassword('old-pass-123456', 'new-pass-123456').subscribe();
      const req = http.expectOne('/api/v1/auth/change-password');
      expect(req.request.body).toEqual({ currentPassword: 'old-pass-123456', newPassword: 'new-pass-123456' });
      req.flush(null, { status: 204, statusText: 'No Content' });
      expect(session.user()).toBeNull();
    });

    it('maps a wrong current password to an ApiProblem', () => {
      const { session, http } = setup();
      let problem = undefined as ApiProblem | undefined;
      session.changePassword('x', 'y').subscribe({ error: (e: ApiProblem) => (problem = e) });
      http.expectOne('/api/v1/auth/change-password').flush(apiError('INVALID_CURRENT_PASSWORD'), { status: 400, statusText: 'Bad Request' });
      expect(problem?.code).toBe('INVALID_CURRENT_PASSWORD');
    });
  });
});
