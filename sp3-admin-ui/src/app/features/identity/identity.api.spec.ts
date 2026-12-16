import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { IdentityAdminApi } from './identity.api';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(IdentityAdminApi), http: TestBed.inject(HttpTestingController) };
}

describe('IdentityAdminApi', () => {
  it('lists tenant users with paging and filters', () => {
    const { api, http } = setup();
    api.tenantUsers('t 1', { page: 1, size: 20, status: 'ACTIVE', q: ' ada ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/tenants/t%201/users');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('page')).toBe('1');
    expect(req.request.params.get('size')).toBe('20');
    expect(req.request.params.get('status')).toBe('ACTIVE');
    expect(req.request.params.get('q')).toBe('ada');
    req.flush(makePage([]));
  });

  it('omits empty filters', () => {
    const { api, http } = setup();
    api.platformUsers({ page: 0, size: 20, q: '  ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/platform/users');
    expect(req.request.params.has('status')).toBe(false);
    expect(req.request.params.has('q')).toBe(false);
    req.flush(makePage([]));
  });

  it('posts the owner invitation with the name only', () => {
    const { api, http } = setup();
    api.inviteOwner('abc', 'Olive Owner').subscribe();
    const req = http.expectOne('/api/v1/tenants/abc/owner-invitation');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ displayName: 'Olive Owner' });
    req.flush({});
  });

  it('invites, changes status and re-invites a platform user', () => {
    const { api, http } = setup();
    api.invitePlatformUser('a@sp3.test', 'Ann').subscribe();
    const invite = http.expectOne('/api/v1/platform/users');
    expect(invite.request.method).toBe('POST');
    expect(invite.request.body).toEqual({ email: 'a@sp3.test', displayName: 'Ann' });
    invite.flush({});

    api.setPlatformUserStatus('u1', 'DEACTIVATED').subscribe();
    const patch = http.expectOne('/api/v1/platform/users/u1');
    expect(patch.request.method).toBe('PATCH');
    expect(patch.request.body).toEqual({ status: 'DEACTIVATED' });
    patch.flush({});

    api.reinvitePlatformUser('u1').subscribe();
    const re = http.expectOne('/api/v1/platform/users/u1/invitation');
    expect(re.request.method).toBe('POST');
    re.flush({});
  });

  it('converts errors to an ApiProblem', () => {
    const { api, http } = setup();
    let problem: ApiProblem | undefined = undefined as ApiProblem | undefined;
    api.reinvitePlatformUser('u1').subscribe({ error: (e: ApiProblem) => (problem = e) });
    http.expectOne('/api/v1/platform/users/u1/invitation').flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    expect(problem?.code).toBe('FORBIDDEN');
    expect(problem?.traceId).toBe('trace-123');
  });
});
