import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { NoticeService } from '../../shared/notice.service';
import { apiError, buttonByText, installDialogPolyfill, makeTenant, setValue } from '../../../testing/helpers';
import { TenantDetailPage } from './tenant-detail.page';

async function setup(tenant = makeTenant()) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'tenants/:id', component: TenantDetailPage }], withComponentInputBinding()),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/tenants/abc', TenantDetailPage);
  harness.detectChanges();
  http.expectOne('/api/v1/tenants/abc').flush(tenant);
  await settle(harness);
  const el = harness.routeNativeElement as HTMLElement;
  return { harness, http, el };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

describe('TenantDetailPage', () => {
  it('shows the tenant and only the transitions the server allows', async () => {
    const { el } = await setup();
    expect(el.querySelector('h1')?.textContent).toContain('Acme Corp');
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Pending');
    expect(buttonByText(el, 'Activate')).toBeDefined();
    expect(buttonByText(el, 'Close tenant')).toBeDefined();
    expect(buttonByText(el, 'Suspend')).toBeUndefined();
    expect(buttonByText(el, 'Reactivate')).toBeUndefined();
  });

  it('offers no transitions and no editing for a closed tenant', async () => {
    const { el } = await setup(makeTenant({ status: 'CLOSED', allowedTransitions: [] }));
    expect(el.textContent).toContain('No further status changes are possible for a Closed tenant');
    expect(buttonByText(el, 'Activate')).toBeUndefined();
    expect(buttonByText(el, 'Save changes')).toBeUndefined();
    expect(el.querySelector<HTMLInputElement>('#e-name')?.disabled).toBe(true);
    expect(el.textContent).toContain('A closed tenant can no longer be edited.');
  });

  it('shows not-found without a retry button', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'tenants/:id', component: TenantDetailPage }], withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    const harness = await RouterTestingHarness.create();
    const http = TestBed.inject(HttpTestingController);
    await harness.navigateByUrl('/tenants/abc', TenantDetailPage);
    harness.detectChanges();
    http.expectOne('/api/v1/tenants/abc').flush(apiError('TENANT_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    const el = harness.routeNativeElement as HTMLElement;
    expect(el.textContent).toContain('Tenant not found');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('activates a tenant: sends If-Match with the version and shows the new status', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Activate')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    expect(el.querySelector('#status-dialog-title')?.textContent).toContain('Activate');

    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    const req = http.expectOne('/api/v1/tenants/abc/status');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"0"');
    expect(req.request.body).toEqual({ status: 'ACTIVE' });

    req.flush(makeTenant({ status: 'ACTIVE', version: 1, allowedTransitions: ['SUSPENDED', 'CLOSED'] }));
    await settle(harness);
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Active');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
    expect(buttonByText(el, 'Suspend')).toBeDefined();
    expect(TestBed.inject(NoticeService).current()?.text).toContain('Active');
  });

  it('requires a reason to suspend and sends nothing without one', async () => {
    const { harness, http, el } = await setup(makeTenant({ status: 'ACTIVE', allowedTransitions: ['SUSPENDED', 'CLOSED'] }));
    buttonByText(el, 'Suspend')?.click();
    await settle(harness);
    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    http.expectNone('/api/v1/tenants/abc/status');
    expect(el.querySelector('#s-reason-err')?.textContent).toContain('A reason is required');

    const reason = el.querySelector<HTMLTextAreaElement>('#s-reason');
    if (reason) setValue(reason, '  Payment overdue ');
    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    const req = http.expectOne('/api/v1/tenants/abc/status');
    expect(req.request.body).toEqual({ status: 'SUSPENDED', reason: 'Payment overdue' });
  });

  it('warns that closing is irreversible', async () => {
    const { harness, el } = await setup();
    buttonByText(el, 'Close tenant')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.textContent).toContain('This cannot be undone');
  });

  it('cancelling the dialog sends nothing', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Activate')?.click();
    await settle(harness);
    buttonByText(el, 'Cancel')?.click();
    await settle(harness);
    http.expectNone('/api/v1/tenants/abc/status');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
  });

  it('handles a version conflict by offering a reload', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Activate')?.click();
    await settle(harness);
    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    http
      .expectOne('/api/v1/tenants/abc/status')
      .flush(apiError('TENANT_VERSION_CONFLICT', 'The resource was changed by someone else. Reload it and try again.'), {
        status: 409,
        statusText: 'Conflict',
      });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('changed by someone else');

    buttonByText(el, 'Reload tenant')?.click();
    await settle(harness);
    http.expectOne('/api/v1/tenants/abc').flush(makeTenant({ status: 'ACTIVE', version: 1, allowedTransitions: ['SUSPENDED', 'CLOSED'] }));
    await settle(harness);
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Active');
  });

  it('shows an invalid-transition conflict from the server without changing the displayed status', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Activate')?.click();
    await settle(harness);
    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    http
      .expectOne('/api/v1/tenants/abc/status')
      .flush(apiError('INVALID_TENANT_TRANSITION', 'A closed tenant cannot be reactivated or changed.'), {
        status: 409,
        statusText: 'Conflict',
      });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('cannot be reactivated');
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Pending');
  });

  it('shows a permission error inside the dialog for 403', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Activate')?.click();
    await settle(harness);
    buttonByText(el, 'Confirm')?.click();
    await settle(harness);
    http.expectOne('/api/v1/tenants/abc/status').flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('You do not have permission');
  });

  it('saves only the changed fields with If-Match', async () => {
    const { harness, http, el } = await setup(makeTenant({ version: 4 }));
    const name = el.querySelector<HTMLInputElement>('#e-name');
    if (name) setValue(name, 'Acme Renamed');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle(harness);
    const req = http.expectOne('/api/v1/tenants/abc');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    expect(req.request.body).toEqual({ name: 'Acme Renamed' });

    req.flush(makeTenant({ name: 'Acme Renamed', version: 5 }));
    await settle(harness);
    expect(el.querySelector('h1')?.textContent).toContain('Acme Renamed');
    expect(TestBed.inject(NoticeService).current()?.text).toContain('saved');
  });

  it('does not call the API when nothing changed', async () => {
    const { harness, http, el } = await setup();
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/tenants/abc');
    expect(TestBed.inject(NoticeService).current()?.text).toContain('no changes');
  });

  it('validates the edit form before sending', async () => {
    const { harness, http, el } = await setup();
    const email = el.querySelector<HTMLInputElement>('#e-email');
    if (email) setValue(email, 'nope');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/tenants/abc');
    expect(el.querySelector('#e-email-err')?.textContent).toContain('valid e-mail');
  });

  it('maps server validation errors from an edit onto the field', async () => {
    const { harness, http, el } = await setup();
    const name = el.querySelector<HTMLInputElement>('#e-name');
    if (name) setValue(name, 'Something');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle(harness);
    http
      .expectOne('/api/v1/tenants/abc')
      .flush(apiError('VALIDATION_FAILED', 'The request is invalid.', [{ field: 'name', message: 'Must not be blank.' }]), {
        status: 400,
        statusText: 'Bad Request',
      });
    await settle(harness);
    expect(el.querySelector('#e-name-err')?.textContent).toContain('Must not be blank.');
  });
});
