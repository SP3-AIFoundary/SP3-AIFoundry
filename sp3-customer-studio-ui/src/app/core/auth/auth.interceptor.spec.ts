import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { AUTH_TOKEN_PROVIDER, AuthTokenProvider } from './auth-token.provider';
import { authInterceptor } from './auth.interceptor';

function setup(provider?: AuthTokenProvider) {
  TestBed.configureTestingModule({
    providers: [
      provideHttpClient(withInterceptors([authInterceptor])),
      provideHttpClientTesting(),
      ...(provider ? [{ provide: AUTH_TOKEN_PROVIDER, useValue: provider }] : []),
    ],
  });
  return { http: TestBed.inject(HttpClient), ctrl: TestBed.inject(HttpTestingController) };
}

describe('authInterceptor', () => {
  it('sends no Authorization header while no identity provider is wired (default)', () => {
    const { http, ctrl } = setup();
    http.get('/api/v1/knowledge-bases').subscribe();
    const req = ctrl.expectOne('/api/v1/knowledge-bases');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush({});
  });

  it('adds the bearer token to API calls when a provider supplies one', () => {
    const { http, ctrl } = setup({ getAccessToken: () => of('tok-1') });
    http.get('/api/v1/knowledge-bases').subscribe();
    const req = ctrl.expectOne('/api/v1/knowledge-bases');
    expect(req.request.headers.get('Authorization')).toBe('Bearer tok-1');
    req.flush({});
  });

  it('never attaches the token to other origins', () => {
    const { http, ctrl } = setup({ getAccessToken: () => of('tok-1') });
    http.get('https://example.org/data').subscribe();
    const req = ctrl.expectOne('https://example.org/data');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush({});
  });

  it('never attaches the token to the public authentication calls', () => {
    const { http, ctrl } = setup({ getAccessToken: () => of('tok-1') });
    for (const path of ['login', 'refresh', 'logout', 'invitations/accept']) {
      http.post(`/api/v1/auth/${path}`, {}).subscribe();
      const req = ctrl.expectOne(`/api/v1/auth/${path}`);
      expect(req.request.headers.has('Authorization')).toBe(false);
      req.flush({});
    }
  });

  it('does attach the token to authenticated auth calls such as change-password', () => {
    const { http, ctrl } = setup({ getAccessToken: () => of('tok-1') });
    http.post('/api/v1/auth/change-password', {}).subscribe();
    const req = ctrl.expectOne('/api/v1/auth/change-password');
    expect(req.request.headers.get('Authorization')).toBe('Bearer tok-1');
    req.flush({});
  });
});
