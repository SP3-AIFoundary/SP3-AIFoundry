import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { KnowledgeApi } from './knowledge.api';
import { makeKb } from './knowledge.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(KnowledgeApi), http: TestBed.inject(HttpTestingController) };
}

describe('KnowledgeApi', () => {
  it('lists with paging, status and trimmed search text', () => {
    const { api, http } = setup();
    api.list({ page: 2, size: 50, status: 'ALL', q: '  hand ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/knowledge-bases');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('page')).toBe('2');
    expect(req.request.params.get('size')).toBe('50');
    expect(req.request.params.get('status')).toBe('ALL');
    expect(req.request.params.get('q')).toBe('hand');
    req.flush(makePage([makeKb()]));
  });

  it('leaves the search parameter out when there is no text', () => {
    const { api, http } = setup();
    api.list({ page: 0, size: 20, status: 'ACTIVE', q: '   ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/knowledge-bases');
    expect(req.request.params.has('q')).toBe(false);
    req.flush(makePage([]));
  });

  it('reads one knowledge base by id', () => {
    const { api, http } = setup();
    api.get('kb-1').subscribe();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1');
    expect(req.request.method).toBe('GET');
    req.flush(makeKb());
  });

  it('creates with a POST body and no If-Match', () => {
    const { api, http } = setup();
    api.create({ name: 'Handbook', description: 'About' }).subscribe();
    const req = http.expectOne('/api/v1/knowledge-bases');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ name: 'Handbook', description: 'About' });
    expect(req.request.headers.has('If-Match')).toBe(false);
    req.flush(makeKb());
  });

  it('sends the version of the last read as a quoted If-Match on every change', () => {
    const { api, http } = setup();
    api.update('kb-1', 3, { name: 'New' }).subscribe();
    const update = http.expectOne('/api/v1/knowledge-bases/kb-1');
    expect(update.request.method).toBe('PATCH');
    expect(update.request.headers.get('If-Match')).toBe('"3"');
    update.flush(makeKb({ version: 4 }));

    api.archive('kb-1', 4).subscribe();
    const archive = http.expectOne('/api/v1/knowledge-bases/kb-1/archive');
    expect(archive.request.method).toBe('POST');
    expect(archive.request.headers.get('If-Match')).toBe('"4"');
    archive.flush(makeKb({ version: 5, status: 'ARCHIVED' }));

    api.restore('kb-1', 5).subscribe();
    const restore = http.expectOne('/api/v1/knowledge-bases/kb-1/restore');
    expect(restore.request.method).toBe('POST');
    expect(restore.request.headers.get('If-Match')).toBe('"5"');
    restore.flush(makeKb({ version: 6 }));
  });

  it('escapes the id in the URL', () => {
    const { api, http } = setup();
    api.get('a/b').subscribe();
    http.expectOne('/api/v1/knowledge-bases/a%2Fb').flush(makeKb());
  });

  it('turns every failure into an ApiProblem', () => {
    const { api, http } = setup();
    let problem: unknown;
    api.update('kb-1', 0, { name: 'X' }).subscribe({ error: (e: unknown) => (problem = e) });
    http.expectOne('/api/v1/knowledge-bases/kb-1').flush(apiError('KB_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    expect(problem).toBeInstanceOf(ApiProblem);
    expect((problem as ApiProblem).code).toBe('KB_VERSION_CONFLICT');
    expect((problem as ApiProblem).traceId).toBe('trace-123');
  });
});
