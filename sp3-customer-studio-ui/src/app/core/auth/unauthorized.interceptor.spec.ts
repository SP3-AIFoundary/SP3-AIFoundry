import { Component } from '@angular/core';
import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { apiError, makeLoginResponse } from '../../../testing/helpers';
import { AUTH_TOKEN_PROVIDER } from './auth-token.provider';
import { authInterceptor } from './auth.interceptor';
import { SessionService } from './session.service';
import { unauthorizedInterceptor } from './unauthorized.interceptor';

@Component({ template: '' })
class Stub {}

function setup() {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'login', component: Stub }, { path: '**', component: Stub }]),
      provideHttpClient(withInterceptors([unauthorizedInterceptor, authInterceptor])),
      provideHttpClientTesting(),
      { provide: AUTH_TOKEN_PROVIDER, useExisting: SessionService },
    ],
  });
  const session = TestBed.inject(SessionService);
  const http = TestBed.inject(HttpTestingController);
  session.login('ada@sp3.test', 'secret-pass-123').subscribe();
  http.expectOne('/api/v1/auth/login').flush(makeLoginResponse());
  return { session, http, client: TestBed.inject(HttpClient) };
}

const unauthorized = { status: 401, statusText: 'Unauthorized' };

describe('unauthorizedInterceptor', () => {
  it('attaches the token, and on a 401 refreshes the session once and repeats the request with the new token', () => {
    const { http, client } = setup();
    let result: unknown;
    client.get('/api/v1/knowledge-bases').subscribe((r) => (result = r));

    const first = http.expectOne('/api/v1/knowledge-bases');
    expect(first.request.headers.get('Authorization')).toBe('Bearer tok-1');
    first.flush(apiError('UNAUTHENTICATED'), unauthorized);

    http.expectOne('/api/v1/auth/refresh').flush(makeLoginResponse({ accessToken: 'tok-2' }));
    const retry = http.expectOne('/api/v1/knowledge-bases');
    expect(retry.request.headers.get('Authorization')).toBe('Bearer tok-2');
    retry.flush({ ok: true });
    expect(result).toEqual({ ok: true });
  });

  it('gives up and signs the user out when the refresh is refused', () => {
    const { session, http, client } = setup();
    let error: unknown;
    client.get('/api/v1/knowledge-bases').subscribe({ error: (e: unknown) => (error = e) });
    http.expectOne('/api/v1/knowledge-bases').flush(apiError('UNAUTHENTICATED'), unauthorized);
    http.expectOne('/api/v1/auth/refresh').flush(apiError('INVALID_REFRESH_TOKEN'), unauthorized);
    expect(error).toBeInstanceOf(HttpErrorResponse);
    expect((error as HttpErrorResponse).status).toBe(401);
    expect(session.user()).toBeNull();
    http.verify();
  });

  it('retries only once: a second 401 ends the session', () => {
    const { session, http, client } = setup();
    let error: unknown;
    client.get('/api/v1/knowledge-bases').subscribe({ error: (e: unknown) => (error = e) });
    http.expectOne('/api/v1/knowledge-bases').flush(apiError('UNAUTHENTICATED'), unauthorized);
    http.expectOne('/api/v1/auth/refresh').flush(makeLoginResponse({ accessToken: 'tok-2' }));
    http.expectOne('/api/v1/knowledge-bases').flush(apiError('UNAUTHENTICATED'), unauthorized);
    expect((error as HttpErrorResponse).status).toBe(401);
    expect(session.user()).toBeNull();
    http.verify();
  });

  it('does not touch other failures: a 403 or 500 passes straight through', () => {
    const { session, http, client } = setup();
    const statuses: number[] = [];
    client.get('/api/v1/knowledge-bases').subscribe({ error: (e: HttpErrorResponse) => statuses.push(e.status) });
    http.expectOne('/api/v1/knowledge-bases').flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    client.get('/api/v1/knowledge-bases').subscribe({ error: (e: HttpErrorResponse) => statuses.push(e.status) });
    http.expectOne('/api/v1/knowledge-bases').flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    expect(statuses).toEqual([403, 500]);
    expect(session.user()).not.toBeNull();
    http.verify();
  });

  it('does not treat a failed sign-in as an expired session', () => {
    const { http, client } = setup();
    let status = 0;
    client.post('/api/v1/auth/login', {}).subscribe({ error: (e: HttpErrorResponse) => (status = e.status) });
    const req = http.expectOne('/api/v1/auth/login');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush(apiError('INVALID_CREDENTIALS'), unauthorized);
    expect(status).toBe(401);
    http.verify();
  });

  it('never sends the token to another origin and ignores its 401', () => {
    const { session, http, client } = setup();
    let status = 0;
    client.get('https://example.org/data').subscribe({ error: (e: HttpErrorResponse) => (status = e.status) });
    const req = http.expectOne('https://example.org/data');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush('no', unauthorized);
    expect(status).toBe(401);
    expect(session.user()).not.toBeNull();
    http.verify();
  });
});
