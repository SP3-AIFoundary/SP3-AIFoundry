import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { SubscriptionAdminApi } from './subscription.api';
import { makeBreakdown, makePlan, makeSubscription, makeUsageSummary } from './subscription.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(SubscriptionAdminApi), http: TestBed.inject(HttpTestingController) };
}

describe('SubscriptionAdminApi', () => {
  it('creates and updates plans, sending If-Match with the version', () => {
    const { api, http } = setup();
    api.createPlan({ code: 'TEAM', name: 'Team', description: null, limits: { max_users: 5 } }).subscribe();
    let req = http.expectOne('/api/v1/platform/plans');
    expect(req.request.method).toBe('POST');
    expect(req.request.body.limits).toEqual({ max_users: 5 });
    req.flush(makePlan());

    api.updatePlan('p 1', 7, { status: 'RETIRED' }).subscribe();
    req = http.expectOne('/api/v1/platform/plans/p%201');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"7"');
    req.flush(makePlan());
  });

  it('assigns a plan without If-Match the first time and with it afterwards', () => {
    const { api, http } = setup();
    const body = { planId: 'pl1', status: 'ACTIVE' as const, limitOverrides: {} };
    api.assign('abc', null, body).subscribe();
    let req = http.expectOne('/api/v1/platform/tenants/abc/subscription');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.has('If-Match')).toBe(false);
    req.flush(makeSubscription());

    api.assign('abc', 4, body).subscribe();
    req = http.expectOne('/api/v1/platform/tenants/abc/subscription');
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    req.flush(makeSubscription());
  });

  it('passes the period and split only when set', () => {
    const { api, http } = setup();
    api.usageSummary({ from: '2026-12-01', by: 'model' }).subscribe();
    let req = http.expectOne((r) => r.url === '/api/v1/platform/usage/summary');
    expect(req.request.params.get('from')).toBe('2026-12-01');
    expect(req.request.params.has('to')).toBe(false);
    expect(req.request.params.has('by')).toBe(false);
    req.flush(makeUsageSummary());

    api.usageBreakdown({ by: 'model', tenantId: 't1' }).subscribe();
    req = http.expectOne((r) => r.url === '/api/v1/platform/usage/breakdown');
    expect(req.request.params.get('by')).toBe('model');
    expect(req.request.params.get('tenantId')).toBe('t1');
    req.flush(makeBreakdown());
  });

  it('turns errors into ApiProblem', () => {
    const { api, http } = setup();
    let caught: unknown;
    api.plans().subscribe({ error: (e: unknown) => (caught = e) });
    http.expectOne('/api/v1/platform/plans').flush(apiError('PLAN_IN_USE'), { status: 409, statusText: 'Conflict' });
    expect(caught).toBeInstanceOf(ApiProblem);
    expect((caught as ApiProblem).code).toBe('PLAN_IN_USE');
  });
});
