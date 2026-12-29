import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, setValue } from '../../../testing/helpers';
import { PlansPage } from './plans.page';
import { makePlan } from './subscription.testing';

const PLANS = '/api/v1/platform/plans';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(PlansPage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('PlansPage', () => {
  it('lists plans with their limits and subscriber count', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush([makePlan({ subscribers: 3 })]);
    await settle();
    expect(el.textContent).toContain('Team');
    expect(el.textContent).toContain('5 GB');
    expect(el.textContent).toContain('No limit');
    expect(el.textContent).toContain('3');
  });

  it('does not offer to retire the DEFAULT plan', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush([makePlan({ code: 'DEFAULT', name: 'Default' })]);
    await settle();
    expect(buttonByText(el, 'Retire')).toBeUndefined();
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush(apiError('SERVER_ERROR', 'x', [], 'trace-5'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-5');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(PLANS).flush([]);
    await settle();
    expect(el.textContent).not.toContain('trace-5');
  });

  it('creates a plan from the typed limits', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush([]);
    await settle();
    buttonByText(el, 'New plan')?.click();
    await settle();
    setValue(el.querySelector('#plan-code') as HTMLInputElement, 'TEAM');
    setValue(el.querySelector('#plan-name') as HTMLInputElement, 'Team');
    setValue(el.querySelector('#plan-max_users') as HTMLInputElement, '10');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne((r) => r.url === PLANS && r.method === 'POST');
    expect(req.request.body).toEqual({ code: 'TEAM', name: 'Team', description: null, limits: { max_users: 10 } });
    req.flush(makePlan());
    http.expectOne(PLANS).flush([makePlan()]);
    await settle();
    expect(el.textContent).toContain('Plan TEAM was created');
  });

  it('validates the code and the limits before sending', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush([]);
    await settle();
    buttonByText(el, 'New plan')?.click();
    await settle();
    setValue(el.querySelector('#plan-code') as HTMLInputElement, 'team');
    setValue(el.querySelector('#plan-max_users') as HTMLInputElement, 'x');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    http.expectNone((r) => r.method === 'POST');
    expect(el.textContent).toContain('capital letters');
    expect(el.textContent).toContain('Enter a name');
    expect(el.textContent).toContain('must be a whole number');
  });

  it('retires a plan with its version and explains a refusal', async () => {
    const { http, el, settle } = setup();
    http.expectOne(PLANS).flush([makePlan({ version: 6, subscribers: 2 })]);
    await settle();
    buttonByText(el, 'Retire')?.click();
    const req = http.expectOne('/api/v1/platform/plans/pl1');
    expect(req.request.headers.get('If-Match')).toBe('"6"');
    expect(req.request.body).toEqual({ status: 'RETIRED' });
    req.flush(apiError('PLAN_IN_USE'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('Tenants are still on this plan');
  });
});
