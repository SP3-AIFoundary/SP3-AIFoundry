import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText } from '../../../testing/helpers';
import { PlatformUsagePage } from './platform-usage.page';
import { makeBreakdown, makeTotals, makeUsageSummary } from './subscription.testing';

const SUMMARY = (r: { url: string }) => r.url === '/api/v1/platform/usage/summary';
const BREAKDOWN = (r: { url: string }) => r.url === '/api/v1/platform/usage/breakdown';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(PlatformUsagePage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('PlatformUsagePage', () => {
  it('shows totals and the split by tenant', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUMMARY).flush(makeUsageSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown());
    await settle();
    expect(el.textContent).toContain('Acme Corp');
    expect(el.textContent).toContain('0.00054 USD');
    expect(el.textContent).toContain('360');
  });

  it('says cost is unknown when no price applied, and notes missing token counts', async () => {
    const { http, el, settle } = setup();
    const unknown = makeTotals({ estimatedCost: [], unknownCostRequests: 3, unreportedRequests: 2 });
    http.expectOne(SUMMARY).flush(makeUsageSummary({ totals: unknown }));
    http.expectOne(BREAKDOWN).flush(makeBreakdown({ rows: [{ key: 't1', label: 'Acme Corp', totals: unknown }] }));
    await settle();
    expect(el.textContent).toContain('Unknown');
    expect(el.textContent).toContain('without token counts');
  });

  it('says so when nothing was recorded', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUMMARY).flush(makeUsageSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown({ rows: [] }));
    await settle();
    expect(el.textContent).toContain('No usage in this period');
  });

  it('asks again with the chosen split', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUMMARY).flush(makeUsageSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown());
    await settle();
    const select = el.querySelector('#u-by') as HTMLSelectElement;
    select.value = 'model';
    select.dispatchEvent(new Event('change'));
    http.expectOne(SUMMARY).flush(makeUsageSummary());
    const req = http.expectOne(BREAKDOWN);
    expect(req.request.params.get('by')).toBe('model');
    req.flush(makeBreakdown({ by: 'model', rows: [{ key: 'OPENAI/m1', label: 'OPENAI/m1', totals: makeTotals() }] }));
    await settle();
    expect(el.textContent).toContain('OPENAI/m1');
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup();
    http.expectOne(SUMMARY).flush(apiError('SERVER_ERROR', 'x', [], 'trace-7'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-7');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(SUMMARY).flush(makeUsageSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown());
    await settle();
    expect(el.textContent).toContain('Acme Corp');
  });
});
