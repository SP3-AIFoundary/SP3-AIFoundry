import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { AssistantApi } from './assistant.api';
import { makeDetail, makeSummary } from './assistant.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(AssistantApi), http: TestBed.inject(HttpTestingController) };
}

const URL = '/api/v1/assistants';

describe('AssistantApi', () => {
  it('lists with paging, status and trimmed search text', () => {
    const { api, http } = setup();
    api.list({ page: 1, size: 50, status: 'ALL', q: ' hr ' }).subscribe();
    const req = http.expectOne((r) => r.url === URL);
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('page')).toBe('1');
    expect(req.request.params.get('size')).toBe('50');
    expect(req.request.params.get('status')).toBe('ALL');
    expect(req.request.params.get('q')).toBe('hr');
    req.flush(makePage([makeSummary()]));
  });

  it('creates with a body and no If-Match', () => {
    const { api, http } = setup();
    api.create({ name: 'A' }).subscribe();
    const req = http.expectOne(URL);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ name: 'A' });
    expect(req.request.headers.has('If-Match')).toBe(false);
    req.flush(makeDetail());
  });

  it.each([
    ['update', (a: AssistantApi) => a.update('as-1', 3, { name: 'A' } as never), 'PUT', '/as-1'],
    ['publish', (a: AssistantApi) => a.publish('as-1', 3), 'POST', '/as-1/publish'],
    ['archive', (a: AssistantApi) => a.archive('as-1', 3), 'POST', '/as-1/archive'],
    ['restore', (a: AssistantApi) => a.restore('as-1', 3), 'POST', '/as-1/restore'],
    ['copy to draft', (a: AssistantApi) => a.copyToDraft('as-1', 3, 2), 'POST', '/as-1/versions/2/copy-to-draft'],
  ])('sends the version as a quoted If-Match when you %s', (_name, call, method, path) => {
    const { api, http } = setup();
    call(api).subscribe();
    const req = http.expectOne(URL + path);
    expect(req.request.method).toBe(method);
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    req.flush(makeDetail());
  });

  it('replaces the access list with If-Match', () => {
    const { api, http } = setup();
    api.setAccess('as-1', 4, 'RESTRICTED', [{ type: 'ROLE', id: 'r-1' }]).subscribe();
    const req = http.expectOne(`${URL}/as-1/access`);
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    expect(req.request.body).toEqual({ mode: 'RESTRICTED', principals: [{ type: 'ROLE', id: 'r-1' }] });
    req.flush({});
  });

  it('asks for chat models only', () => {
    const { api, http } = setup();
    api.chatModels().subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/models');
    expect(req.request.params.get('purpose')).toBe('CHAT');
    req.flush([]);
  });

  it('sends the playground question and source in the body, never in the URL', () => {
    const { api, http } = setup();
    api.playground('as-1', 'secret question', 'DRAFT').subscribe();
    const req = http.expectOne(`${URL}/as-1/playground/search`);
    expect(req.request.method).toBe('POST');
    expect(req.request.urlWithParams).not.toContain('secret');
    expect(req.request.body).toEqual({ query: 'secret question', source: 'DRAFT' });
    req.flush({});
  });

  it('encodes identifiers', () => {
    const { api, http } = setup();
    api.get('a/b').subscribe();
    http.expectOne(`${URL}/a%2Fb`).flush(makeDetail());
  });

  it('converts errors to an ApiProblem with the code and trace id', () => {
    const { api, http } = setup();
    let caught: unknown;
    api.publish('as-1', 3).subscribe({ error: (e: unknown) => (caught = e) });
    http.expectOne(`${URL}/as-1/publish`).flush(apiError('ASSISTANT_NOT_READY', 'x', [{ field: 'instructions', message: 'Write them.' }]), {
      status: 409,
      statusText: 'Conflict',
    });
    expect(caught).toBeInstanceOf(ApiProblem);
    const p = caught as ApiProblem;
    expect(p.code).toBe('ASSISTANT_NOT_READY');
    expect(p.traceId).toBe('trace-123');
    expect(p.details).toHaveLength(1);
  });
});
