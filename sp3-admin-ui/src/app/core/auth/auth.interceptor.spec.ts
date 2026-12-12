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
    http.get('/api/v1/tenants').subscribe();
    const req = ctrl.expectOne('/api/v1/tenants');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush({});
  });

  it('adds the bearer token to API calls when a provider supplies one', () => {
    const { http, ctrl } = setup({ getAccessToken: () => of('tok-1') });
    http.get('/api/v1/tenants').subscribe();
    const req = ctrl.expectOne('/api/v1/tenants');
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
});
