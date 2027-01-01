import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuditApi } from './audit.api';

describe('AuditApi', () => {
  function setup() {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    return { api: TestBed.inject(AuditApi), http: TestBed.inject(HttpTestingController) };
  }

  it('sends only filled filters, the limit and the cursor', () => {
    const { api, http } = setup();
    api.list({ action: 'LOGIN', outcome: '', resourceType: ' ' }, 'c1').subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/audit-logs');
    expect(req.request.params.get('action')).toBe('LOGIN');
    expect(req.request.params.has('outcome')).toBe(false);
    expect(req.request.params.has('resourceType')).toBe(false);
    expect(req.request.params.get('limit')).toBe('50');
    expect(req.request.params.get('cursor')).toBe('c1');
    req.flush({ items: [], nextCursor: null, from: '', to: '', limit: 50 });
  });

  it('reads the export headers', () => {
    const { api, http } = setup();
    let result: { rows: number; truncated: boolean } | undefined;
    api.exportCsv({}).subscribe((r) => (result = r));
    http.expectOne((r) => r.url === '/api/v1/audit-logs/export').flush(new Blob(['x']), { headers: { 'X-Export-Rows': '7', 'X-Export-Truncated': 'true' } });
    expect(result).toMatchObject({ rows: 7, truncated: true });
  });

  it('always sends If-Match, also for version 0', () => {
    const { api, http } = setup();
    api.setRetention(0, { conversationDays: 90, usageRecordDays: null }).subscribe();
    const a = http.expectOne('/api/v1/governance/retention');
    expect(a.request.method).toBe('PUT');
    expect(a.request.headers.get('If-Match')).toBe('"0"');
    a.flush({});
    api.setLegalHold(4, { active: false, reason: null }).subscribe();
    const b = http.expectOne('/api/v1/governance/legal-hold');
    expect(b.request.headers.get('If-Match')).toBe('"4"');
    b.flush({});
  });

  it('turns errors into ApiProblem', () => {
    const { api, http } = setup();
    let code = '';
    api.retention().subscribe({ error: (e) => (code = e.code) });
    http.expectOne('/api/v1/governance/retention').flush({ code: 'FORBIDDEN', message: 'm', traceId: 't', details: [] }, { status: 403, statusText: 'Forbidden' });
    expect(code).toBe('FORBIDDEN');
  });
});
