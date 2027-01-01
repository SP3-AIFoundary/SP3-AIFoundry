import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, installDialogPolyfill, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { DocumentDetail } from './document.models';
import { DocumentDetailPage } from './document-detail.page';
import { makeDetail, makeDoc, makeJob, makeVersion } from './document.testing';
import { AccessPanel } from '../access/access-panel';
import { AccessPanelStub } from '../access/access-panel.stub';

const URL_ = '/api/v1/documents/doc-1';

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

async function setup(detail: DocumentDetail = makeDetail(), permissions = ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE']) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'documents/:id', component: DocumentDetailPage }], withComponentInputBinding()), provideHttpClient(), provideHttpClientTesting()],
  });
  // The access panel has its own spec; here it is replaced so that its requests do not get in the way.
  TestBed.overrideComponent(DocumentDetailPage, { remove: { imports: [AccessPanel] }, add: { imports: [AccessPanelStub] } });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/documents/doc-1', DocumentDetailPage);
  harness.detectChanges();
  http.expectOne(URL_).flush(detail);
  await settle(harness);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

const dialogSubmit = (el: HTMLElement) => el.querySelector<HTMLButtonElement>('dialog button[type="submit"]');

describe('DocumentDetailPage', () => {
  it('shows the document with its state as text, the current version, all versions and the processing history', async () => {
    const v2 = makeVersion({ versionId: 'ver-2', versionNumber: 2, originalFileName: 'Manual v2.pdf' });
    const { el } = await setup(
      makeDetail({
        document: makeDoc({ currentVersion: v2 }),
        versions: [v2, makeVersion()],
        ingestionHistory: [makeJob({ jobId: 'job-2', versionNumber: 2 }), makeJob({ status: 'FAILED', errorCode: 'EXTRACTION_FAILED', attemptCount: 1 })],
      }),
    );
    expect(el.querySelector('h1')?.textContent).toContain('Manual.pdf');
    expect(el.querySelector('.page-head .badge')?.textContent?.trim()).toBe('Ready');
    expect(el.querySelector('a[href="/knowledge-bases/kb-1"]')).not.toBeNull();
    expect(el.textContent).toContain('Manual v2.pdf');
    expect(el.textContent).toContain('(current)');
    expect(el.querySelectorAll('#versions-h ~ .table-wrap tbody tr').length).toBe(2);
    expect(el.querySelectorAll('#history-h ~ .table-wrap tbody tr').length).toBe(2);
    expect(el.textContent).toContain('Succeeded');
    expect(el.textContent).toContain('1 of 3');
    expect(el.textContent).toContain('could not be read');
    expect(el.textContent).not.toContain('checksum');
  });

  it('explains a failed version and offers a retry that queues it again', async () => {
    const failed = makeDoc({ currentVersion: makeVersion({ processingStatus: 'FAILED', errorCode: 'NO_TEXT_EXTRACTED', pageCount: null, chunkCount: null }) });
    const { harness, http, el } = await setup(makeDetail({ document: failed }));
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('Scanned documents');
    buttonByText(el, 'Retry processing')?.click();
    await settle(harness);
    const req = http.expectOne(`${URL_}/retry`);
    expect(req.request.method).toBe('POST');
    req.flush(makeDoc({ currentVersion: makeVersion({ processingStatus: 'QUEUED' }) }));
    await settle(harness);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('queued');
    http.expectOne(URL_).flush(makeDetail({ document: makeDoc({ currentVersion: makeVersion({ processingStatus: 'QUEUED' }) }) }));
    await settle(harness);
    expect(el.textContent).toContain('Waiting to be processed');
    expect(buttonByText(el, 'Retry processing')).toBeUndefined();
  });

  it('shows no retry button for a document that is ready', async () => {
    const { el } = await setup();
    expect(buttonByText(el, 'Retry processing')).toBeUndefined();
    expect(buttonByText(el, 'Upload new version')).toBeDefined();
    expect(buttonByText(el, 'Archive')).toBeDefined();
  });

  it('uploads a new version and shows the new state', async () => {
    const { harness, http, el } = await setup();
    const input = el.querySelector<HTMLInputElement>('input[type="file"]');
    if (!input) throw new Error('no file input');
    Object.defineProperty(input, 'files', { value: [new File(['x'], 'v2.pdf')], configurable: true });
    input.dispatchEvent(new Event('change', { bubbles: true }));
    await settle(harness);
    const req = http.expectOne(`${URL_}/versions`);
    expect((req.request.body as FormData).get('file')).toBeInstanceOf(File);
    req.flush(makeDoc());
    await settle(harness);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('new version');
    http.expectOne(URL_).flush(makeDetail());
  });

  it('shows the server reason when a new version is refused', async () => {
    const { harness, http, el } = await setup();
    const input = el.querySelector<HTMLInputElement>('input[type="file"]');
    if (!input) throw new Error('no file input');
    Object.defineProperty(input, 'files', { value: [new File(['x'], 'same.pdf')], configurable: true });
    input.dispatchEvent(new Event('change', { bubbles: true }));
    await settle(harness);
    http.expectOne(`${URL_}/versions`).flush(apiError('DOCUMENT_DUPLICATE'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('Duplicate content');
  });

  it('archives after a confirmation, using the version as If-Match', async () => {
    const { harness, http, el } = await setup(makeDetail({ document: makeDoc({ version: 3 }) }));
    buttonByText(el, 'Archive')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    http.expectNone(`${URL_}/archive`);
    dialogSubmit(el)?.click();
    await settle(harness);
    const req = http.expectOne(`${URL_}/archive`);
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    req.flush(makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 4 }));
    await settle(harness);
    http.expectOne(URL_).flush(makeDetail({ document: makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 4 }) }));
    await settle(harness);
    expect(el.textContent).toContain('archived and read-only');
    expect(buttonByText(el, 'Restore')).toBeDefined();
    expect(buttonByText(el, 'Upload new version')).toBeUndefined();
    expect(TestBed.inject(NoticeService).current()?.text).toContain('archived');
  });

  it('offers permanent deletion only to owners and only for archived documents', async () => {
    const archived = makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 5 });
    const a = await setup(makeDetail({ document: archived }));
    expect(buttonByText(a.el, 'Delete permanently')).toBeUndefined();
    TestBed.resetTestingModule();
    const b = await setup(makeDetail({ document: makeDoc() }), ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE', 'TENANT_GOVERNANCE_MANAGE']);
    expect(buttonByText(b.el, 'Delete permanently')).toBeUndefined();
  });

  it('deletes permanently after a confirmation, using the version as If-Match', async () => {
    const archived = makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 5 });
    const { harness, http, el } = await setup(makeDetail({ document: archived }), ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE', 'TENANT_GOVERNANCE_MANAGE']);
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    buttonByText(el, 'Delete permanently')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.textContent).toContain('cannot be restored');
    http.expectNone(URL_);
    dialogSubmit(el)?.click();
    await settle(harness);
    const req = http.expectOne(URL_);
    expect(req.request.method).toBe('DELETE');
    expect(req.request.headers.get('If-Match')).toBe('"5"');
    req.flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('deleted permanently');
    expect(navigate).toHaveBeenCalledWith(['/knowledge-bases', 'kb-1']);
  });

  it('explains a legal hold when deletion is refused', async () => {
    const archived = makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 5 });
    const { harness, http, el } = await setup(makeDetail({ document: archived }), ['TENANT_DOC_READ', 'TENANT_DOC_MANAGE', 'TENANT_GOVERNANCE_MANAGE']);
    buttonByText(el, 'Delete permanently')?.click();
    await settle(harness);
    dialogSubmit(el)?.click();
    await settle(harness);
    http.expectOne(URL_).flush(apiError('LEGAL_HOLD_ACTIVE'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('legal hold');
  });

  it('restores an archived document', async () => {
    const archived = makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 5 });
    const { harness, http, el } = await setup(makeDetail({ document: archived }));
    buttonByText(el, 'Restore')?.click();
    await settle(harness);
    dialogSubmit(el)?.click();
    await settle(harness);
    const req = http.expectOne(`${URL_}/restore`);
    expect(req.request.headers.get('If-Match')).toBe('"5"');
    req.flush(makeDoc({ version: 6 }));
    await settle(harness);
    http.expectOne(URL_).flush(makeDetail({ document: makeDoc({ version: 6 }) }));
    await settle(harness);
    expect(buttonByText(el, 'Archive')).toBeDefined();
  });

  it('after a stale-version conflict explains it and reloads on request', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Archive')?.click();
    await settle(harness);
    dialogSubmit(el)?.click();
    await settle(harness);
    http.expectOne(`${URL_}/archive`).flush(apiError('DOCUMENT_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('dialog .banner')?.textContent).toContain('changed by someone else');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    buttonByText(el, 'Reload document')?.click();
    await settle(harness);
    expect(el.querySelector('dialog[open]')).toBeNull();
    expect(el.querySelector('[aria-busy="true"]')).not.toBeNull();
    http.expectOne(URL_).flush(makeDetail({ document: makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z', version: 4 }) }));
    await settle(harness);
    expect(el.textContent).toContain('archived and read-only');
  });

  it('offers no actions to read-only users', async () => {
    const { el } = await setup(makeDetail(), ['TENANT_DOC_READ']);
    expect(buttonByText(el, 'Upload new version')).toBeUndefined();
    expect(buttonByText(el, 'Archive')).toBeUndefined();
    expect(buttonByText(el, 'Retry processing')).toBeUndefined();
  });

  it('keeps asking while the version is being processed', async () => {
    const spy = vi.spyOn(globalThis, 'setTimeout');
    const { el } = await setup(makeDetail({ document: makeDoc({ currentVersion: makeVersion({ processingStatus: 'PROCESSING' }) }) }));
    expect(el.textContent).toContain('being processed');
    expect(spy.mock.calls.some((c) => c[1] === 3000)).toBe(true);
    spy.mockRestore();
  });

  it('shows not-found without a retry button', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({
      providers: [provideRouter([{ path: 'documents/:id', component: DocumentDetailPage }], withComponentInputBinding()), provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).user.set(makeSessionUser());
    const harness = await RouterTestingHarness.create();
    const http = TestBed.inject(HttpTestingController);
    await harness.navigateByUrl('/documents/doc-1', DocumentDetailPage);
    harness.detectChanges();
    http.expectOne(URL_).flush(apiError('DOCUMENT_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    const el = harness.routeNativeElement as HTMLElement;
    expect(el.textContent).toContain('Document not found');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('shows the access panel and the visibility of the document to people who manage documents', async () => {
    const managers = await setup(makeDetail({ document: makeDoc({ accessMode: 'RESTRICTED' }) }));
    expect(managers.el.querySelector('[data-testid="access-panel-stub"]')).not.toBeNull();
    expect(managers.el.textContent).toContain('Only listed people and departments');
  });

  it('shows the visibility but not the access panel to people who only read documents', async () => {
    const { el } = await setup(makeDetail({ document: makeDoc({ accessMode: 'TENANT' }) }), ['TENANT_DOC_READ']);
    expect(el.querySelector('[data-testid="access-panel-stub"]')).toBeNull();
    expect(el.textContent).toContain('Everyone in the organisation');
  });
});
