import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { PlatformUser } from './identity.models';
import { PlatformUsersPage } from './platform-users.page';

const URL_ = (r: { url: string }) => r.url === '/api/v1/platform/users';

function user(o: Partial<PlatformUser> = {}): PlatformUser {
  return {
    userId: 'u2',
    email: 'bob@sp3.test',
    displayName: 'Bob Ops',
    status: 'ACTIVE',
    roles: ['PLATFORM_ADMIN'],
    lastLoginAt: '2026-12-10T08:00:00Z',
    invitationExpiresAt: null,
    ...o,
  };
}

function setup(permissions = ['PLATFORM_USER_READ', 'PLATFORM_USER_MANAGE']) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ userId: 'u1', permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(PlatformUsersPage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('PlatformUsersPage', () => {
  it('lists operators and hides the actions on the own row', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user({ userId: 'u1', displayName: 'Ada Admin' }), user()]));
    await settle();
    const rows = el.querySelectorAll('tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('(you)');
    expect(rows[0].querySelectorAll('button').length).toBe(0);
    expect(rows[1].textContent).toContain('Deactivate');
  });

  it('is read only without the manage permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_USER_READ']);
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    expect(el.querySelector('#p-email')).toBeNull();
    expect(buttonByText(el, 'Deactivate')).toBeUndefined();
    expect(el.querySelectorAll('th').length).toBe(5);
  });

  it('shows empty and error states', async () => {
    const a = setup();
    a.http.expectOne(URL_).flush(makePage([]));
    await a.settle();
    expect(a.el.textContent).toContain('No operators found');
    TestBed.resetTestingModule();

    const b = setup();
    b.http.expectOne(URL_).flush(apiError('FORBIDDEN', 'no', [], 'trace-5'), { status: 403, statusText: 'Forbidden' });
    await b.settle();
    expect(b.el.textContent).toContain('trace-5');
  });

  it('applies the filters from the first page', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#pf-q') as HTMLInputElement, ' bob ');
    const sel = el.querySelector<HTMLSelectElement>('#pf-status') as HTMLSelectElement;
    sel.value = 'DEACTIVATED';
    el.querySelector('form[role=search]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(URL_);
    expect(req.request.params.get('q')).toBe('bob');
    expect(req.request.params.get('status')).toBe('DEACTIVATED');
    expect(req.request.params.get('page')).toBe('0');
    req.flush(makePage([]));
    await settle();
    expect(buttonByText(el, 'Clear filters')).toBeDefined();
  });

  it('needs a confirmation before deactivating, and cancel sends nothing', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    buttonByText(el, 'Deactivate')?.click();
    await settle();
    http.expectNone('/api/v1/platform/users/u2');
    buttonByText(el, 'Cancel')?.click();
    await settle();
    http.expectNone('/api/v1/platform/users/u2');
    expect(buttonByText(el, 'Deactivate')).toBeDefined();
  });

  it('deactivates after confirmation and reloads', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    buttonByText(el, 'Deactivate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    const req = http.expectOne('/api/v1/platform/users/u2');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.body).toEqual({ status: 'DEACTIVATED' });
    req.flush(user({ status: 'DEACTIVATED' }));
    http.expectOne(URL_).flush(makePage([user({ status: 'DEACTIVATED' })]));
    await settle();
    expect(el.textContent).toContain('was deactivated');
    expect(buttonByText(el, 'Reactivate')).toBeDefined();
  });

  it('reactivates after confirmation', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user({ status: 'DEACTIVATED' })]));
    await settle();
    buttonByText(el, 'Reactivate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    const req = http.expectOne('/api/v1/platform/users/u2');
    expect(req.request.body).toEqual({ status: 'ACTIVE' });
    req.flush(user());
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    expect(el.textContent).toContain('was reactivated');
  });

  it('shows the server error when a status change is refused', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user()]));
    await settle();
    buttonByText(el, 'Deactivate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    http.expectOne('/api/v1/platform/users/u2').flush(apiError('LAST_PLATFORM_ADMIN', 'last', [], 'trace-3'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.querySelector('.banner')?.textContent).toContain('trace-3');
    expect(buttonByText(el, 'Deactivate')).toBeDefined();
  });

  it('invites an operator and reports delivery honestly', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([]));
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#p-email') as HTMLInputElement, ' new@sp3.test ');
    setValue(el.querySelector<HTMLInputElement>('#p-name') as HTMLInputElement, ' New Op ');
    el.querySelector('form[aria-labelledby=invite-h]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne((r) => r.url === '/api/v1/platform/users' && r.method === 'POST');
    expect(req.request.body).toEqual({ email: 'new@sp3.test', displayName: 'New Op' });
    req.flush({ user: user({ status: 'INVITED' }), invitation: { expiresAt: '2026-12-20T00:00:00Z', deliveryStatus: 'NOT_DELIVERED' } });
    http.expectOne((r) => r.url === '/api/v1/platform/users' && r.method === 'GET').flush(makePage([user({ status: 'INVITED' })]));
    await settle();
    expect(el.querySelector('[role=status]')?.textContent).toContain('could not be delivered');
  });

  it('validates the invitation form before sending', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([]));
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#p-email') as HTMLInputElement, 'not-an-email');
    el.querySelector('form[aria-labelledby=invite-h]')?.dispatchEvent(new Event('submit'));
    await settle();
    http.expectNone((r) => r.method === 'POST');
    expect(el.querySelector('#p-email-err')).not.toBeNull();
    expect(el.querySelector('#p-name-err')).not.toBeNull();
  });

  it('sends an invitation again for an invited operator', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL_).flush(makePage([user({ status: 'INVITED', lastLoginAt: null, invitationExpiresAt: '2026-12-20T00:00:00Z' })]));
    await settle();
    buttonByText(el, 'Send invitation again')?.click();
    const req = http.expectOne('/api/v1/platform/users/u2/invitation');
    expect(req.request.method).toBe('POST');
    req.flush({ user: user({ status: 'INVITED' }), invitation: { expiresAt: '2026-12-21T00:00:00Z', deliveryStatus: 'WRITTEN_TO_LOCAL_FILE' } });
    http.expectOne(URL_).flush(makePage([]));
    await settle();
    expect(el.textContent).toContain('Invitation sent again');
  });
});
