import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makeSessionUser, makeTenant, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { Tenant } from '../tenants/tenant.models';
import { makePlan, makeSubscription } from './subscription.testing';
import { TenantSubscriptionPanel } from './tenant-subscription.panel';

const SUB = '/api/v1/platform/tenants/abc/subscription';
const PLANS = '/api/v1/platform/plans';

function setup(permissions = ['PLATFORM_PLAN_MANAGE'], tenant: Tenant = makeTenant({ status: 'ACTIVE' })) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(TenantSubscriptionPanel);
  fixture.componentRef.setInput('tenant', tenant);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('TenantSubscriptionPanel', () => {
  it('shows nothing and calls nothing without the permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_TENANT_READ']);
    await settle();
    http.expectNone(SUB);
    expect(el.textContent?.trim()).toBe('');
  });

  it('shows the plan, status and an override next to the plan value', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(makeSubscription({ effectiveLimits: { max_users: 50 }, limitOverrides: { max_users: 50 } }));
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    expect(el.textContent).toContain('Team');
    expect(el.textContent).toContain('override; the plan says 10');
  });

  it('says plainly that a tenant without a subscription uses DEFAULT', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(makeSubscription({ fallback: true, version: null, planCode: 'DEFAULT', planName: 'Default' }));
    http.expectOne(PLANS).flush([]);
    await settle();
    expect(el.textContent).toContain('uses the DEFAULT plan');
    expect(buttonByText(el, 'Assign a plan')).toBeDefined();
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(apiError('SERVER_ERROR', 'x', [], 'trace-9'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-9');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(SUB).flush(makeSubscription());
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    expect(el.textContent).toContain('Team');
  });

  it('saves a change with the version and the typed overrides', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(makeSubscription());
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    buttonByText(el, 'Change plan or limits')?.click();
    await settle();
    setValue(el.querySelector('#ts-max_users') as HTMLInputElement, '25');
    (el.querySelector('#ts-status') as HTMLSelectElement).value = 'SUSPENDED';
    (el.querySelector('#ts-status') as HTMLSelectElement).dispatchEvent(new Event('change'));
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(SUB);
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    expect(req.request.body).toEqual({ planId: 'pl1', status: 'SUSPENDED', limitOverrides: { max_users: 25 } });
    req.flush(makeSubscription({ status: 'SUSPENDED' }));
    await settle();
    expect(el.textContent).toContain('were saved');
  });

  it('does not send when a limit is not a whole number', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(makeSubscription());
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    buttonByText(el, 'Change plan or limits')?.click();
    await settle();
    setValue(el.querySelector('#ts-max_users') as HTMLInputElement, '2.5');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    http.expectNone(SUB);
    expect(el.textContent).toContain('must be a whole number');
  });

  it('explains a stale version', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUB).flush(makeSubscription());
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    buttonByText(el, 'Change plan or limits')?.click();
    await settle();
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    http.expectOne(SUB).flush(apiError('SUBSCRIPTION_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('Someone else changed this');
  });

  it('is read only for a closed tenant', async () => {
    const { http, el, settle } = setup(undefined, makeTenant({ status: 'CLOSED' }));
    http.expectOne(SUB).flush(makeSubscription());
    http.expectOne(PLANS).flush([]);
    await settle();
    expect(buttonByText(el, 'Change plan or limits')).toBeUndefined();
  });
});
