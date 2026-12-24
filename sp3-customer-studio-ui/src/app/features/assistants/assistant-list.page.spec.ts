import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { convertToParamMap, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, makePage, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { AssistantListPage, parseAssistantQuery } from './assistant-list.page';
import { makeSummary } from './assistant.testing';

async function setup(url = '/assistants') {
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'assistants', component: AssistantListPage }]), provideHttpClient(), provideHttpClientTesting()],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions: ['TENANT_ASSISTANT_MANAGE'] }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, AssistantListPage);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

describe('parseAssistantQuery', () => {
  it('applies defaults', () => {
    expect(parseAssistantQuery(convertToParamMap({}))).toEqual({ page: 0, size: 20, status: 'OPEN', q: undefined });
  });

  it('ignores invalid or hostile values', () => {
    expect(parseAssistantQuery(convertToParamMap({ page: '-3', size: '9999', status: 'DELETED', q: '  ' }))).toEqual({
      page: 0,
      size: 20,
      status: 'OPEN',
      q: undefined,
    });
  });

  it('accepts valid values and limits the search text', () => {
    expect(parseAssistantQuery(convertToParamMap({ page: '2', size: '50', status: 'ARCHIVED', q: ' hr ' }))).toEqual({
      page: 2,
      size: 50,
      status: 'ARCHIVED',
      q: 'hr',
    });
    expect(parseAssistantQuery(convertToParamMap({ q: 'x'.repeat(300) })).q).toHaveLength(100);
  });
});

describe('AssistantListPage', () => {
  it('shows a loading state, then the assistants with status as text and a link to each', async () => {
    const { harness, http, el } = await setup();
    expect(el.querySelector('[aria-busy="true"]')).not.toBeNull();
    const req = http.expectOne((r) => r.url === '/api/v1/assistants');
    expect(req.request.params.get('status')).toBe('OPEN');
    req.flush(
      makePage([
        makeSummary(),
        makeSummary({ assistantId: 'as-2', name: 'IT helper', status: 'DRAFT', currentVersionNumber: null, needsAttention: false }),
        makeSummary({ assistantId: 'as-3', name: 'Broken', needsAttention: true, hasDraft: true }),
      ]),
    );
    await settle(harness);
    expect(el.querySelector('[aria-busy="true"]')).toBeNull();
    expect(el.querySelector('a[href="/assistants/as-1"]')?.textContent).toContain('HR helper');
    const badges = Array.from(el.querySelectorAll('.badge')).map((b) => b.textContent?.trim());
    expect(badges).toContain('Published');
    expect(badges).toContain('Draft');
    expect(badges).toContain('Needs attention');
    expect(el.textContent).toContain('Version 1');
    expect(el.textContent).toContain('None');
    expect(el.textContent).toContain('unpublished changes');
    expect(el.querySelector('a[href="/assistants/new"]')).not.toBeNull();
  });

  it('offers to create the first assistant when there are none', async () => {
    const { harness, http, el } = await setup();
    http.expectOne((r) => r.url === '/api/v1/assistants').flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No assistants yet');
  });

  it('says when filters hide everything', async () => {
    const { harness, http, el } = await setup('/assistants?status=ARCHIVED');
    const req = http.expectOne((r) => r.url === '/api/v1/assistants');
    expect(req.request.params.get('status')).toBe('ARCHIVED');
    req.flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No assistants match your filters');
  });

  it('shows a plain error with the reference and can retry', async () => {
    const { harness, http, el } = await setup();
    http.expectOne((r) => r.url === '/api/v1/assistants').flush(apiError('INTERNAL', 'secret detail'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    expect(el.textContent).toContain('Something went wrong');
    expect(el.textContent).toContain('trace-123');
    expect(el.textContent).not.toContain('secret detail');
    Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Try again')!.click();
    http.expectOne((r) => r.url === '/api/v1/assistants').flush(makePage([makeSummary()]));
    await settle(harness);
    expect(el.textContent).toContain('HR helper');
  });
});
