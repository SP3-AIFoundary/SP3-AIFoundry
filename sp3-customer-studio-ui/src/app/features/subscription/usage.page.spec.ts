import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { makeBreakdown, makeMine, makeSummary, makeTotals } from './subscription.testing';
import { UsagePage } from './usage.page';

const ME = (r: { url: string }) => r.url === '/api/v1/usage/me';
const SUMMARY = (r: { url: string }) => r.url === '/api/v1/usage/summary';
const BREAKDOWN = (r: { url: string }) => r.url === '/api/v1/usage/breakdown';

function setup(permissions: string[]) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(UsagePage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('UsagePage', () => {
  it('shows only the own numbers to a member and asks for nothing else', async () => {
    const { http, el, settle } = setup(['TENANT_ASSISTANT_USE']);
    http.expectOne(ME).flush(makeMine());
    await settle();
    http.expectNone(SUMMARY);
    http.expectNone(BREAKDOWN);
    expect(el.textContent).toContain('Your own use');
    expect(el.textContent).not.toContain('Whole organisation');
    expect(el.querySelector('#u-by')).toBeNull();
  });

  it('shows the organisation totals and the split to an administrator', async () => {
    const { http, el, settle } = setup(['TENANT_USAGE_READ']);
    http.expectOne(ME).flush(makeMine());
    http.expectOne(SUMMARY).flush(makeSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown());
    await settle();
    expect(el.textContent).toContain('Whole organisation');
    expect(el.textContent).toContain('2026-12-29');
    expect(el.textContent).toContain('0.00072 USD');
  });

  it('asks again with the chosen split and names people by label', async () => {
    const { http, el, settle } = setup(['TENANT_USAGE_READ']);
    http.expectOne(ME).flush(makeMine());
    http.expectOne(SUMMARY).flush(makeSummary());
    http.expectOne(BREAKDOWN).flush(makeBreakdown());
    await settle();
    const select = el.querySelector('#u-by') as HTMLSelectElement;
    select.value = 'user';
    select.dispatchEvent(new Event('change'));
    http.expectOne(ME).flush(makeMine());
    http.expectOne(SUMMARY).flush(makeSummary());
    const req = http.expectOne(BREAKDOWN);
    expect(req.request.params.get('by')).toBe('user');
    req.flush(makeBreakdown({ by: 'user', rows: [{ key: 'u1', label: 'Tina Tenant', totals: makeTotals() }] }));
    await settle();
    expect(el.textContent).toContain('Tina Tenant');
    expect(el.textContent).not.toContain('@');
  });

  it('says cost is unknown rather than zero when no price applied', async () => {
    const { http, el, settle } = setup(['TENANT_ASSISTANT_USE']);
    http.expectOne(ME).flush(makeMine({ totals: makeTotals({ estimatedCost: [], unknownCostRequests: 2 }) }));
    await settle();
    expect(el.textContent).toContain('Unknown');
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup(['TENANT_ASSISTANT_USE']);
    http.expectOne(ME).flush(apiError('SERVER_ERROR', 'x', [], 'trace-4'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-4');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(ME).flush(makeMine());
    await settle();
    expect(el.textContent).toContain('Your own use');
  });
});
