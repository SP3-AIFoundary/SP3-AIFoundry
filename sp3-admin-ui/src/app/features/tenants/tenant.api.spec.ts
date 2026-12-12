import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ApiProblem } from '../../core/api/api-problem';
import { apiError, makeTenant } from '../../../testing/helpers';
import { TenantApi, endOfLocalDayIso, startOfLocalDayIso } from './tenant.api';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(TenantApi), ctrl: TestBed.inject(HttpTestingController) };
}

describe('TenantApi', () => {
  it('lists with paging and sorting, omitting blank filters', () => {
    const { api, ctrl } = setup();
    api.list({ page: 2, size: 50, sort: 'name,asc', q: '   ' }).subscribe();
    const req = ctrl.expectOne((r) => r.url === '/api/v1/tenants');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('page')).toBe('2');
    expect(req.request.params.get('size')).toBe('50');
    expect(req.request.params.get('sort')).toBe('name,asc');
    expect(req.request.params.has('q')).toBe(false);
    expect(req.request.params.has('status')).toBe(false);
    req.flush({ items: [], page: 2, size: 50, totalElements: 0, totalPages: 0 });
  });

  it('sends trimmed search text, status and date range as instants', () => {
    const { api, ctrl } = setup();
    api
      .list({ page: 0, size: 20, sort: 'createdAt,desc', q: ' acme ', status: 'ACTIVE', createdFrom: '2026-12-01', createdTo: '2026-12-31' })
      .subscribe();
    const req = ctrl.expectOne((r) => r.url === '/api/v1/tenants');
    expect(req.request.params.get('q')).toBe('acme');
    expect(req.request.params.get('status')).toBe('ACTIVE');
    expect(req.request.params.get('createdFrom')).toBe(startOfLocalDayIso('2026-12-01'));
    expect(req.request.params.get('createdTo')).toBe(endOfLocalDayIso('2026-12-31'));
    req.flush({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
  });

  it('treats a local day as 24 hours from start to end', () => {
    const ms = new Date(endOfLocalDayIso('2026-12-01')).getTime() - new Date(startOfLocalDayIso('2026-12-01')).getTime();
    expect(ms).toBe(24 * 60 * 60 * 1000 - 1);
  });

  it('gets one tenant, encoding the id', () => {
    const { api, ctrl } = setup();
    api.get('a/b c').subscribe();
    ctrl.expectOne('/api/v1/tenants/a%2Fb%20c').flush(makeTenant());
  });

  it('creates a tenant with POST and the exact body', () => {
    const { api, ctrl } = setup();
    const body = { name: 'Acme', slug: 'acme', ownerContactEmail: 'o@a.co' };
    api.create(body).subscribe();
    const req = ctrl.expectOne('/api/v1/tenants');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual(body);
    req.flush(makeTenant());
  });

  it('updates details with PATCH and If-Match carrying the version', () => {
    const { api, ctrl } = setup();
    api.update('abc', 3, { name: 'New' }).subscribe();
    const req = ctrl.expectOne('/api/v1/tenants/abc');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({ name: 'New' });
    req.flush(makeTenant());
  });

  it('changes status with PATCH /status and If-Match', () => {
    const { api, ctrl } = setup();
    api.changeStatus('abc', 7, { status: 'SUSPENDED', reason: 'overdue' }).subscribe();
    const req = ctrl.expectOne('/api/v1/tenants/abc/status');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"7"');
    expect(req.request.body).toEqual({ status: 'SUSPENDED', reason: 'overdue' });
    req.flush(makeTenant({ status: 'SUSPENDED' }));
  });

  it('converts HTTP errors into ApiProblem', () => {
    const { api, ctrl } = setup();
    let caught: unknown;
    api.get('abc').subscribe({ error: (e) => (caught = e) });
    ctrl.expectOne('/api/v1/tenants/abc').flush(apiError('TENANT_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    expect(caught instanceof ApiProblem).toBe(true);
    expect((caught as ApiProblem).kind).toBe('not-found');
    expect((caught as ApiProblem).traceId).toBe('trace-123');
  });
});
