import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { AccessApi } from './access.api';
import { makeAccess, makeDepartmentDetail, makeSearch, makeTenantMember } from './access.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(AccessApi), http: TestBed.inject(HttpTestingController) };
}

describe('AccessApi', () => {
  it('lists departments with paging and trimmed search text, and leaves an empty search out', () => {
    const { api, http } = setup();
    api.listDepartments(1, 20, '  fin ').subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/departments');
    expect(req.request.params.get('page')).toBe('1');
    expect(req.request.params.get('size')).toBe('20');
    expect(req.request.params.get('q')).toBe('fin');
    req.flush(makePage([]));
    api.listDepartments(0, 20, '   ').subscribe();
    const again = http.expectOne((r) => r.url === '/api/v1/departments');
    expect(again.request.params.has('q')).toBe(false);
    again.flush(makePage([]));
  });

  it('creates a department with name and description', () => {
    const { api, http } = setup();
    api.createDepartment('Legal', null).subscribe();
    const req = http.expectOne('/api/v1/departments');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ name: 'Legal', description: null });
    req.flush(makeDepartmentDetail());
  });

  it('renames, replaces members and deletes with If-Match carrying the department version', () => {
    const { api, http } = setup();
    api.updateDepartment('dep-1', 2, 'Tax', 'x').subscribe();
    const rename = http.expectOne('/api/v1/departments/dep-1');
    expect(rename.request.method).toBe('PUT');
    expect(rename.request.headers.get('If-Match')).toBe('"2"');
    expect(rename.request.body).toEqual({ name: 'Tax', description: 'x' });
    rename.flush(makeDepartmentDetail());

    api.setMembers('dep-1', 3, ['u-1', 'u-2']).subscribe();
    const members = http.expectOne('/api/v1/departments/dep-1/members');
    expect(members.request.method).toBe('PUT');
    expect(members.request.headers.get('If-Match')).toBe('"3"');
    expect(members.request.body).toEqual({ userIds: ['u-1', 'u-2'] });
    members.flush(makeDepartmentDetail());

    api.deleteDepartment('dep-1', 4).subscribe();
    const del = http.expectOne('/api/v1/departments/dep-1');
    expect(del.request.method).toBe('DELETE');
    expect(del.request.headers.get('If-Match')).toBe('"4"');
    del.flush(null, { status: 204, statusText: 'No Content' });
  });

  it('searches the organisation members and does not offer deactivated people', () => {
    const { api, http } = setup();
    let names: string[] = [];
    api.searchMembers(' bo ').subscribe((p) => (names = p.items.map((m) => m.displayName)));
    const req = http.expectOne((r) => r.url === '/api/v1/users');
    expect(req.request.params.get('q')).toBe('bo');
    expect(req.request.params.get('size')).toBe('10');
    req.flush(makePage([makeTenantMember(), makeTenantMember({ userId: 'u-10', displayName: 'Gone', status: 'DEACTIVATED' })]));
    expect(names).toEqual(['Bob Builder']);
  });

  it('reads and replaces who can see a document, with If-Match', () => {
    const { api, http } = setup();
    api.getAccess('doc-1').subscribe();
    http.expectOne('/api/v1/documents/doc-1/access').flush(makeAccess());

    api.setAccess('doc-1', 4, 'RESTRICTED', [{ type: 'USER', id: 'u-1' }]).subscribe();
    const req = http.expectOne('/api/v1/documents/doc-1/access');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    expect(req.request.body).toEqual({ mode: 'RESTRICTED', principals: [{ type: 'USER', id: 'u-1' }] });
    req.flush(makeAccess());
  });

  it('posts a search', () => {
    const { api, http } = setup();
    api.search({ knowledgeBaseIds: ['kb-1'], query: 'refunds', limit: 5 }).subscribe();
    const req = http.expectOne('/api/v1/retrieval/search');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ knowledgeBaseIds: ['kb-1'], query: 'refunds', limit: 5 });
    req.flush(makeSearch());
  });

  it('turns an API error into an ApiProblem with its code', () => {
    const { api, http } = setup();
    let problem: unknown;
    api.search({ knowledgeBaseIds: ['kb-1'], query: 'q' }).subscribe({ error: (e: unknown) => (problem = e) });
    http.expectOne('/api/v1/retrieval/search').flush(apiError('EMBEDDING_UNAVAILABLE', 'down'), { status: 503, statusText: 'Unavailable' });
    expect(problem).toBeInstanceOf(ApiProblem);
    expect((problem as ApiProblem).code).toBe('EMBEDDING_UNAVAILABLE');
  });
});
