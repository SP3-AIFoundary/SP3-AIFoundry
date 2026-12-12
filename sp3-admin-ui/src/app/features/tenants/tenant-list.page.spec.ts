import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { convertToParamMap, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, makePage, makeTenant } from '../../../testing/helpers';
import { TenantListPage, parseListQuery } from './tenant-list.page';

async function setup(url = '/tenants') {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'tenants', component: TenantListPage }]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, TenantListPage);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

const listReq = (http: HttpTestingController): TestRequest => http.expectOne((r) => r.url === '/api/v1/tenants');

async function settle(harness: RouterTestingHarness): Promise<void> {
  harness.detectChanges();
  await harness.fixture.whenStable();
  harness.detectChanges();
}

describe('parseListQuery', () => {
  it('applies defaults', () => {
    const q = parseListQuery(convertToParamMap({}));
    expect(q).toEqual({
      page: 0, size: 20, sort: 'createdAt,desc',
      status: undefined, q: undefined, createdFrom: undefined, createdTo: undefined,
    });
  });

  it('ignores invalid or hostile values', () => {
    const q = parseListQuery(
      convertToParamMap({ page: '-3', size: '9999', sort: 'password,asc', status: 'DELETED', createdFrom: 'yesterday', q: '   ' }),
    );
    expect(q.page).toBe(0);
    expect(q.size).toBe(20);
    expect(q.sort).toBe('createdAt,desc');
    expect(q.status).toBeUndefined();
    expect(q.createdFrom).toBeUndefined();
    expect(q.q).toBeUndefined();
  });

  it('accepts valid values', () => {
    const q = parseListQuery(
      convertToParamMap({ page: '2', size: '50', sort: 'name,asc', status: 'ACTIVE', q: ' acme ', createdFrom: '2026-12-01' }),
    );
    expect(q).toEqual({
      page: 2, size: 50, sort: 'name,asc', status: 'ACTIVE', q: 'acme', createdFrom: '2026-12-01', createdTo: undefined,
    });
  });
});

describe('TenantListPage', () => {
  it('shows a loading state, then the tenants with text status', async () => {
    const { harness, http, el } = await setup();
    expect(el.querySelector('[aria-busy="true"]')).not.toBeNull();

    listReq(http).flush(makePage([makeTenant({ name: 'Acme Corp', status: 'ACTIVE' }), makeTenant({ tenantId: 'x2', name: 'Zed', slug: 'zed' })]));
    await settle(harness);

    expect(el.querySelector('[aria-busy="true"]')).toBeNull();
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.textContent).toContain('Acme Corp');
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Active');
    expect(el.querySelector('tbody a')?.getAttribute('href')).toBe('/tenants/abc');
  });

  it('shows the first-run empty state when there are no tenants and no filters', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No tenants yet');
    expect(el.querySelector('a[href="/tenants/new"]')).not.toBeNull();
  });

  it('shows a filtered-empty state with a clear-filters action', async () => {
    const { harness, http, el } = await setup('/tenants?q=zzz');
    const req = listReq(http);
    expect(req.request.params.get('q')).toBe('zzz');
    req.flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No tenants match your filters');
    expect(buttonByText(el, 'Clear filters')).toBeDefined();
  });

  it('shows an error with a reference and retries on demand', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    expect(el.textContent).toContain('Something went wrong');
    expect(el.textContent).toContain('trace-123');

    buttonByText(el, 'Try again')?.click();
    await settle(harness);
    listReq(http).flush(makePage([makeTenant()]));
    await settle(harness);
    expect(el.querySelectorAll('tbody tr').length).toBe(1);
  });

  it('shows permission-denied and sign-in-required states', async () => {
    const forbidden = await setup();
    listReq(forbidden.http).flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    await settle(forbidden.harness);
    expect(forbidden.el.textContent).toContain('You do not have permission');
    expect(forbidden.el.querySelector('[data-kind="denied"]')).not.toBeNull();
  });

  it('shows sign-in required for 401', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(apiError('UNAUTHENTICATED'), { status: 401, statusText: 'Unauthorized' });
    await settle(harness);
    expect(el.textContent).toContain('Sign-in required');
  });

  it('shows a network error when the server cannot be reached', async () => {
    const { harness, http, el } = await setup();
    listReq(http).error(new ProgressEvent('error'));
    await settle(harness);
    expect(el.textContent).toContain('Cannot reach the server');
  });

  it('sorts by a column through the URL and reloads', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([makeTenant()]));
    await settle(harness);

    buttonByText(el, 'Name')?.click();
    await settle(harness);
    const req = listReq(http);
    expect(req.request.params.get('sort')).toBe('name,asc');
    req.flush(makePage([makeTenant()]));
    await settle(harness);
    expect(el.querySelector('th[aria-sort="ascending"]')).not.toBeNull();
  });

  it('pages forward and disables Next on the last page', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([makeTenant()], { totalElements: 25, totalPages: 2 }));
    await settle(harness);
    expect(buttonByText(el, 'Previous')?.disabled).toBe(true);
    expect(buttonByText(el, 'Next')?.disabled).toBe(false);
    expect(el.textContent).toContain('Page 1 of 2');

    buttonByText(el, 'Next')?.click();
    await settle(harness);
    const req = listReq(http);
    expect(req.request.params.get('page')).toBe('1');
    req.flush(makePage([makeTenant()], { page: 1, totalElements: 25, totalPages: 2 }));
    await settle(harness);
    expect(buttonByText(el, 'Next')?.disabled).toBe(true);
  });

  it('filters by status through the URL', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([makeTenant()]));
    await settle(harness);

    const select = el.querySelector<HTMLSelectElement>('#f-status');
    expect(select).not.toBeNull();
    if (select) {
      select.value = 'SUSPENDED';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    }
    await settle(harness);
    const req = listReq(http);
    expect(req.request.params.get('status')).toBe('SUSPENDED');
    expect(req.request.params.get('page')).toBe('0');
    req.flush(makePage([]));
  });
});
