import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, installDialogPolyfill, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { KbDetailPage } from './kb-detail.page';
import { KnowledgeBase } from './knowledge.models';
import { makeKb } from './knowledge.testing';

const KB_URL = '/api/v1/knowledge-bases/kb-1';

async function setup(kb: KnowledgeBase = makeKb(), permissions = ['TENANT_KB_READ', 'TENANT_KB_MANAGE']) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'knowledge-bases/:id', component: KbDetailPage }], withComponentInputBinding()),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/knowledge-bases/kb-1', KbDetailPage);
  harness.detectChanges();
  http.expectOne(KB_URL).flush(kb);
  await settle(harness);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

const dialogSubmit = (el: HTMLElement) => el.querySelector<HTMLButtonElement>('dialog button[type="submit"]');

describe('KbDetailPage', () => {
  it('shows the knowledge base with its status as text and the documents section', async () => {
    const { el } = await setup();
    expect(el.querySelector('h1')?.textContent).toContain('Product handbook');
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Active');
    expect(el.textContent).toContain('Everything about the product.');
    expect(el.querySelector('app-documents-section')).not.toBeNull();
    expect(el.querySelector('app-embedding-panel')).not.toBeNull();
    expect(el.textContent).toContain('Documents');
    expect(el.querySelector('a[href="/knowledge-bases/kb-1/edit"]')).not.toBeNull();
    expect(buttonByText(el, 'Archive')).toBeDefined();
    expect(buttonByText(el, 'Restore')).toBeUndefined();
  });

  it('says so when there is no description', async () => {
    const { el } = await setup(makeKb({ description: null }));
    expect(el.textContent).toContain('No description.');
  });

  it('offers no actions to read-only users', async () => {
    const { el } = await setup(makeKb(), ['TENANT_KB_READ']);
    expect(el.querySelector('a[href="/knowledge-bases/kb-1/edit"]')).toBeNull();
    expect(buttonByText(el, 'Archive')).toBeUndefined();
    expect(buttonByText(el, 'Restore')).toBeUndefined();
  });

  it('archives after a confirmation and shows the new state', async () => {
    const { harness, http, el } = await setup(makeKb({ version: 2 }));
    buttonByText(el, 'Archive')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    expect(el.querySelector('#confirm-dialog-title')?.textContent).toContain('Archive this knowledge base?');
    http.expectNone(`${KB_URL}/archive`);

    dialogSubmit(el)?.click();
    await settle(harness);
    const req = http.expectOne(`${KB_URL}/archive`);
    expect(req.request.method).toBe('POST');
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    req.flush(makeKb({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 3 }));
    await settle(harness);

    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Archived');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
    expect(buttonByText(el, 'Restore')).toBeDefined();
    expect(el.querySelector('a[href="/knowledge-bases/kb-1/edit"]')).toBeNull();
    expect(el.textContent).toContain('archived and read-only');
    expect(TestBed.inject(NoticeService).current()?.text).toContain('archived');
  });

  it('cancelling the confirmation sends nothing', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Archive')?.click();
    await settle(harness);
    buttonByText(el, 'Cancel')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
    http.expectNone(`${KB_URL}/archive`);
  });

  it('restores an archived knowledge base after a confirmation', async () => {
    const { harness, http, el } = await setup(makeKb({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 5 }));
    expect(el.textContent).toContain('archived and read-only');
    buttonByText(el, 'Restore')?.click();
    await settle(harness);
    expect(el.querySelector('#confirm-dialog-title')?.textContent).toContain('Restore this knowledge base?');

    dialogSubmit(el)?.click();
    await settle(harness);
    const req = http.expectOne(`${KB_URL}/restore`);
    expect(req.request.headers.get('If-Match')).toBe('"5"');
    req.flush(makeKb({ version: 6 }));
    await settle(harness);
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Active');
    expect(buttonByText(el, 'Archive')).toBeDefined();
  });

  it('after a stale-version conflict explains it and reloads on request', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Archive')?.click();
    await settle(harness);
    dialogSubmit(el)?.click();
    await settle(harness);
    http.expectOne(`${KB_URL}/archive`).flush(apiError('KB_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('changed by someone else');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);

    buttonByText(el, 'Reload knowledge base')?.click();
    await settle(harness);
    // while reloading the page content, including the dialog, is replaced by the loading state
    expect(el.querySelector('dialog[open]')).toBeNull();
    expect(el.querySelector('[aria-busy="true"]')).not.toBeNull();
    http.expectOne(KB_URL).flush(makeKb({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 1 }));
    await settle(harness);
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Archived');
  });

  it('shows not-found without a retry button', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'knowledge-bases/:id', component: KbDetailPage }], withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    const harness = await RouterTestingHarness.create();
    const http = TestBed.inject(HttpTestingController);
    await harness.navigateByUrl('/knowledge-bases/kb-1', KbDetailPage);
    harness.detectChanges();
    http.expectOne(KB_URL).flush(apiError('KB_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    const el = harness.routeNativeElement as HTMLElement;
    expect(el.textContent).toContain('Knowledge base not found');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('shows an error with a reference and retries on demand', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'knowledge-bases/:id', component: KbDetailPage }], withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    const harness = await RouterTestingHarness.create();
    const http = TestBed.inject(HttpTestingController);
    await harness.navigateByUrl('/knowledge-bases/kb-1', KbDetailPage);
    harness.detectChanges();
    http.expectOne(KB_URL).flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    const el = harness.routeNativeElement as HTMLElement;
    expect(el.textContent).toContain('trace-123');
    buttonByText(el, 'Try again')?.click();
    await settle(harness);
    http.expectOne(KB_URL).flush(makeKb());
    await settle(harness);
    expect(el.querySelector('h1')?.textContent).toContain('Product handbook');
  });
});
