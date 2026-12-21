import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { convertToParamMap, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, makePage, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { KbListPage, parseKbQuery } from './kb-list.page';
import { makeKb } from './knowledge.testing';

async function setup(url = '/knowledge-bases', permissions = ['TENANT_KB_READ', 'TENANT_KB_MANAGE']) {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'knowledge-bases', component: KbListPage }]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, KbListPage);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

const listReq = (http: HttpTestingController): TestRequest => http.expectOne((r) => r.url === '/api/v1/knowledge-bases');

async function settle(harness: RouterTestingHarness): Promise<void> {
  harness.detectChanges();
  await harness.fixture.whenStable();
  harness.detectChanges();
}

describe('parseKbQuery', () => {
  it('applies defaults', () => {
    expect(parseKbQuery(convertToParamMap({}))).toEqual({ page: 0, size: 20, status: 'ACTIVE', q: undefined });
  });

  it('ignores invalid or hostile values', () => {
    const q = parseKbQuery(convertToParamMap({ page: '-3', size: '9999', status: 'DELETED', q: '   ' }));
    expect(q).toEqual({ page: 0, size: 20, status: 'ACTIVE', q: undefined });
  });

  it('accepts valid values and limits the search text', () => {
    expect(parseKbQuery(convertToParamMap({ page: '2', size: '50', status: 'ALL', q: ' hand ' }))).toEqual({
      page: 2, size: 50, status: 'ALL', q: 'hand',
    });
    expect(parseKbQuery(convertToParamMap({ q: 'x'.repeat(300) })).q).toHaveLength(100);
  });
});

describe('KbListPage', () => {
  it('shows a loading state, then the knowledge bases with text status and a link to each', async () => {
    const { harness, http, el } = await setup();
    expect(el.querySelector('[aria-busy="true"]')).not.toBeNull();

    const req = listReq(http);
    expect(req.request.params.get('status')).toBe('ACTIVE');
    req.flush(makePage([makeKb(), makeKb({ knowledgeBaseId: 'kb-2', name: 'Policies', status: 'ARCHIVED' })]));
    await settle(harness);

    expect(el.querySelector('[aria-busy="true"]')).toBeNull();
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.textContent).toContain('Product handbook');
    expect(Array.from(el.querySelectorAll('.badge')).map((b) => b.textContent?.trim())).toEqual(['Active', 'Archived']);
    expect(el.querySelector('tbody a')?.getAttribute('href')).toBe('/knowledge-bases/kb-1');
  });

  it('offers creation only to people who may manage', async () => {
    const manager = await setup();
    listReq(manager.http).flush(makePage([makeKb()]));
    await settle(manager.harness);
    expect(manager.el.querySelector('a[href="/knowledge-bases/new"]')).not.toBeNull();
  });

  it('hides creation from read-only users', async () => {
    const reader = await setup('/knowledge-bases', ['TENANT_KB_READ']);
    listReq(reader.http).flush(makePage([makeKb()]));
    await settle(reader.harness);
    expect(reader.el.querySelector('a[href="/knowledge-bases/new"]')).toBeNull();
  });

  it('shows the first-run empty state with a create action for managers', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No knowledge bases yet');
    expect(el.querySelectorAll('a[href="/knowledge-bases/new"]').length).toBe(2);
  });

  it('shows a read-only empty state without a create action', async () => {
    const { harness, http, el } = await setup('/knowledge-bases', ['TENANT_KB_READ']);
    listReq(http).flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('An owner or administrator can create them');
    expect(el.querySelector('a[href="/knowledge-bases/new"]')).toBeNull();
  });

  it('shows a filtered-empty state with a clear-filters action', async () => {
    const { harness, http, el } = await setup('/knowledge-bases?q=zzz');
    const req = listReq(http);
    expect(req.request.params.get('q')).toBe('zzz');
    req.flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No knowledge bases match your filters');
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
    listReq(http).flush(makePage([makeKb()]));
    await settle(harness);
    expect(el.querySelectorAll('tbody tr').length).toBe(1);
  });

  it('shows a permission-denied state', async () => {
    const forbidden = await setup();
    listReq(forbidden.http).flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    await settle(forbidden.harness);
    expect(forbidden.el.textContent).toContain('You do not have permission');
    expect(forbidden.el.querySelector('[data-kind="denied"]')).not.toBeNull();
  });

  it('shows a network error when the server cannot be reached', async () => {
    const { harness, http, el } = await setup();
    listReq(http).error(new ProgressEvent('error'));
    await settle(harness);
    expect(el.textContent).toContain('Cannot reach the server');
  });

  it('pages forward and disables Next on the last page', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([makeKb()], { totalElements: 25, totalPages: 2 }));
    await settle(harness);
    expect(buttonByText(el, 'Previous')?.disabled).toBe(true);
    expect(buttonByText(el, 'Next')?.disabled).toBe(false);
    expect(el.textContent).toContain('Page 1 of 2');

    buttonByText(el, 'Next')?.click();
    await settle(harness);
    const req = listReq(http);
    expect(req.request.params.get('page')).toBe('1');
    req.flush(makePage([makeKb()], { page: 1, totalElements: 25, totalPages: 2 }));
    await settle(harness);
    expect(buttonByText(el, 'Next')?.disabled).toBe(true);
  });

  it('filters by status through the URL', async () => {
    const { harness, http, el } = await setup();
    listReq(http).flush(makePage([makeKb()]));
    await settle(harness);

    const select = el.querySelector<HTMLSelectElement>('#f-status');
    expect(select).not.toBeNull();
    if (select) {
      select.value = 'ARCHIVED';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    }
    await settle(harness);
    const req = listReq(http);
    expect(req.request.params.get('status')).toBe('ARCHIVED');
    expect(req.request.params.get('page')).toBe('0');
    req.flush(makePage([]));
  });
});
