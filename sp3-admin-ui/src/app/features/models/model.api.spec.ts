import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { ModelAdminApi } from './model.api';
import { makeAccess, makeModel, makeProvider } from './model.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(ModelAdminApi), http: TestBed.inject(HttpTestingController) };
}

describe('ModelAdminApi', () => {
  it('sends If-Match with the version on provider changes', () => {
    const { api, http } = setup();
    api.updateProvider('p 1', 7, { maxRetries: 1 }).subscribe();
    const req = http.expectOne('/api/v1/platform/model-providers/p%201');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"7"');
    expect(req.request.body).toEqual({ maxRetries: 1 });
    req.flush(makeProvider());
  });

  it('uses the documented verbs and paths for approval, status and secret reference', () => {
    const { api, http } = setup();
    api.approveProvider('p1', 3, 'reviewed').subscribe();
    let req = http.expectOne('/api/v1/platform/model-providers/p1/approval');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ note: 'reviewed' });
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    req.flush(makeProvider());

    api.setProviderStatus('p1', 4, 'ACTIVE').subscribe();
    req = http.expectOne('/api/v1/platform/model-providers/p1/status');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.body).toEqual({ status: 'ACTIVE' });
    req.flush(makeProvider());

    api.setSecretReference('p1', 5, 'projects/demo/secrets/key').subscribe();
    req = http.expectOne('/api/v1/platform/model-providers/p1/secret-reference');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ secretReference: 'projects/demo/secrets/key' });
    expect(req.request.headers.get('If-Match')).toBe('"5"');
    req.flush(makeProvider());
  });

  it('lists models with filters and omits empty ones', () => {
    const { api, http } = setup();
    api.models({ page: 1, size: 20, providerId: 'p1', status: 'ACTIVE', purpose: 'CHAT', q: ' gpt ' }).subscribe();
    let req = http.expectOne((r) => r.url === '/api/v1/platform/models');
    expect(req.request.params.get('providerId')).toBe('p1');
    expect(req.request.params.get('status')).toBe('ACTIVE');
    expect(req.request.params.get('purpose')).toBe('CHAT');
    expect(req.request.params.get('q')).toBe('gpt');
    req.flush(makePage([makeModel()]));

    api.models({ page: 0, size: 20, q: ' ' }).subscribe();
    req = http.expectOne((r) => r.url === '/api/v1/platform/models');
    expect(req.request.params.has('q')).toBe(false);
    expect(req.request.params.has('status')).toBe(false);
    req.flush(makePage([]));
  });

  it('sends price changes with If-Match', () => {
    const { api, http } = setup();
    api.setPrice('m1', 2, { inputPricePerMillion: 1, outputPricePerMillion: 2, currency: 'USD', asOf: '2026-12-01' }).subscribe();
    const req = http.expectOne('/api/v1/platform/models/m1/price');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    req.flush(makeModel());
  });

  it('reads and sets tenant access', () => {
    const { api, http } = setup();
    api.tenantAccess('t1').subscribe();
    http.expectOne('/api/v1/tenants/t1/model-access').flush([makeAccess()]);
    api.setTenantAccess('t1', 'm1', 'CHAT', true).subscribe();
    const req = http.expectOne('/api/v1/tenants/t1/model-access');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ modelId: 'm1', purpose: 'CHAT', enabled: true });
    req.flush(makeAccess());
  });

  it('posts the connection test with no body', () => {
    const { api, http } = setup();
    api.testConnection('m 1').subscribe();
    const req = http.expectOne('/api/v1/platform/models/m%201/test-connection');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toBeNull();
    req.flush({ ok: true, errorCode: null, latencyMs: 10, inputTokens: 1, outputTokens: 1, providerCode: 'X', modelCode: 'y' });
  });

  it('converts errors to an ApiProblem', () => {
    const { api, http } = setup();
    let caught: unknown;
    api.providers().subscribe({ error: (e: unknown) => (caught = e) });
    http.expectOne('/api/v1/platform/model-providers').flush(apiError('FORBIDDEN', 'no'), { status: 403, statusText: 'Forbidden' });
    expect(caught).toBeInstanceOf(ApiProblem);
    expect((caught as ApiProblem).code).toBe('FORBIDDEN');
  });
});
