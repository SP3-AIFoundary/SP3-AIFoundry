import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage, makeSessionUser, makeTenant, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { Tenant } from '../tenants/tenant.models';
import { TenantMember } from './identity.models';
import { TenantUsersPanel } from './tenant-users.panel';

const READ = ['PLATFORM_TENANT_USER_READ'];
const READ_MANAGE = ['PLATFORM_TENANT_USER_READ', 'PLATFORM_TENANT_MANAGE'];

function member(o: Partial<TenantMember> = {}): TenantMember {
  return {
    userId: 'm1',
    email: 'olive@acme.test',
    displayName: 'Olive Owner',
    status: 'ACTIVE',
    accountStatus: 'ACTIVE',
    roles: ['TENANT_OWNER'],
    joinedAt: '2026-12-02T10:00:00Z',
    lastLoginAt: null,
    invitationExpiresAt: null,
    ...o,
  };
}

function setup(permissions: string[] | null, tenant: Tenant = makeTenant()) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  if (permissions) TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(TenantUsersPanel);
  fixture.componentRef.setInput('tenant', tenant);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { fixture, http, el, settle };
}

const USERS_URL = (r: { url: string }) => r.url === '/api/v1/tenants/abc/users';

describe('TenantUsersPanel', () => {
  it('renders nothing and calls nothing without the permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_TENANT_READ']);
    await settle();
    http.expectNone(USERS_URL);
    expect(el.querySelector('section')).toBeNull();
  });

  it('renders nothing when nobody is signed in', async () => {
    const { http, el, settle } = setup(null);
    await settle();
    http.expectNone(USERS_URL);
    expect(el.querySelector('section')).toBeNull();
  });

  it('lists the users with readable roles and status', async () => {
    const { http, el, settle } = setup(READ);
    http.expectOne(USERS_URL).flush(makePage([member(), member({ userId: 'm2', email: 'inv@acme.test', status: 'INVITED', roles: ['TENANT_ADMIN'], invitationExpiresAt: '2026-12-20T00:00:00Z' })]));
    await settle();
    const rows = el.querySelectorAll('tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Owner');
    expect(rows[0].textContent).toContain('Never');
    expect(rows[1].textContent).toContain('Administrator');
    expect(rows[1].querySelector('.badge')?.textContent?.trim()).toBe('Invited');
    expect(el.textContent).toContain('until');
  });

  it('shows an empty state', async () => {
    const { http, el, settle } = setup(READ);
    http.expectOne(USERS_URL).flush(makePage([]));
    await settle();
    expect(el.textContent).toContain('No users yet');
  });

  it('shows the error with its reference and retries', async () => {
    const { http, el, settle } = setup(READ);
    http.expectOne(USERS_URL).flush(apiError('INTERNAL_ERROR', 'boom', [], 'trace-9'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-9');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(USERS_URL).flush(makePage([member()]));
    await settle();
    expect(el.querySelectorAll('tbody tr').length).toBe(1);
  });

  it('offers the invitation only with the manage permission and an open tenant', async () => {
    const a = setup(READ);
    a.http.expectOne(USERS_URL).flush(makePage([]));
    await a.settle();
    expect(a.el.querySelector('#o-name')).toBeNull();
    TestBed.resetTestingModule();

    const b = setup(READ_MANAGE, makeTenant({ status: 'CLOSED' }));
    b.http.expectOne(USERS_URL).flush(makePage([]));
    await b.settle();
    expect(b.el.querySelector('#o-name')).toBeNull();
    TestBed.resetTestingModule();

    const c = setup(READ_MANAGE);
    c.http.expectOne(USERS_URL).flush(makePage([]));
    await c.settle();
    expect(c.el.querySelector('#o-name')).not.toBeNull();
  });

  it('blocks an empty owner name', async () => {
    const { http, el, settle } = setup(READ_MANAGE);
    http.expectOne(USERS_URL).flush(makePage([]));
    await settle();
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    http.expectNone('/api/v1/tenants/abc/owner-invitation');
    expect(el.querySelector('#o-name-err')).not.toBeNull();
  });

  it('sends the invitation, tells the truth about delivery and reloads', async () => {
    const { http, el, settle } = setup(READ_MANAGE);
    http.expectOne(USERS_URL).flush(makePage([]));
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#o-name') as HTMLInputElement, '  Olive Owner ');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne('/api/v1/tenants/abc/owner-invitation');
    expect(req.request.body).toEqual({ displayName: 'Olive Owner' });
    req.flush({ user: member({ status: 'INVITED' }), invitation: { expiresAt: '2026-12-20T00:00:00Z', deliveryStatus: 'WRITTEN_TO_LOCAL_FILE' } });
    http.expectOne(USERS_URL).flush(makePage([member({ status: 'INVITED' })]));
    await settle();
    expect(el.querySelector('[role=status]')?.textContent).toContain('no e-mail was sent');
    expect(el.textContent).not.toContain('token');
    expect(el.querySelectorAll('tbody tr').length).toBe(1);
  });

  it('shows the API error when the invitation fails', async () => {
    const { http, el, settle } = setup(READ_MANAGE);
    http.expectOne(USERS_URL).flush(makePage([]));
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#o-name') as HTMLInputElement, 'Olive');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    http
      .expectOne('/api/v1/tenants/abc/owner-invitation')
      .flush(apiError('USER_ALREADY_EXISTS', 'exists', [], 'trace-7'), { status: 409, statusText: 'Conflict' });
    await settle();
    const banner = el.querySelector('.banner');
    expect(banner?.textContent).toContain('trace-7');
  });
});
