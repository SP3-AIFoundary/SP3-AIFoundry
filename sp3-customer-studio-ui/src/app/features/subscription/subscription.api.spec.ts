import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { SubscriptionApi } from './subscription.api';
import { makeBreakdown, makeMine, makeSummary, makeView } from './subscription.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(SubscriptionApi), http: TestBed.inject(HttpTestingController) };
}

describe('SubscriptionApi', () => {
  it('reads the own plan', () => {
    const { api, http } = setup();
    api.subscription().subscribe();
    const req = http.expectOne('/api/v1/subscription');
    expect(req.request.method).toBe('GET');
    req.flush(makeView());
  });

  it('sends the period, and the split only for the breakdown', () => {
    const { api, http } = setup();
    api.usageSummary({ from: '2026-12-01', to: '2026-12-15', by: 'user' }).subscribe();
    let req = http.expectOne((r) => r.url === '/api/v1/usage/summary');
    expect(req.request.params.get('from')).toBe('2026-12-01');
    expect(req.request.params.get('to')).toBe('2026-12-15');
    expect(req.request.params.has('by')).toBe(false);
    req.flush(makeSummary());

    api.usageBreakdown({ by: 'assistant' }).subscribe();
    req = http.expectOne((r) => r.url === '/api/v1/usage/breakdown');
    expect(req.request.params.get('by')).toBe('assistant');
    expect(req.request.params.has('from')).toBe(false);
    req.flush(makeBreakdown());

    api.myUsage({}).subscribe();
    http.expectOne((r) => r.url === '/api/v1/usage/me').flush(makeMine());
  });

  it('turns errors into ApiProblem', () => {
    const { api, http } = setup();
    let caught: unknown;
    api.subscription().subscribe({ error: (e: unknown) => (caught = e) });
    http.expectOne('/api/v1/subscription').flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    expect(caught).toBeInstanceOf(ApiProblem);
    expect((caught as ApiProblem).code).toBe('FORBIDDEN');
  });
});
