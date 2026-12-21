import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { apiError, buttonByText, makePage, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { DocumentItem } from './document.models';
import { makeDoc, makeVersion } from './document.testing';
import { DocumentsSection } from './documents-section';

const LIST = '/api/v1/knowledge-bases/kb-1/documents';

async function settle(f: ComponentFixture<DocumentsSection>): Promise<void> {
  f.detectChanges();
  await f.whenStable();
  f.detectChanges();
}

async function setup(items: DocumentItem[] = [makeDoc()], opts: { permissions?: string[]; kbActive?: boolean } = {}) {
  TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(
    makeSessionUser({ permissions: opts.permissions ?? ['TENANT_KB_READ', 'TENANT_KB_MANAGE', 'TENANT_DOC_READ', 'TENANT_DOC_MANAGE'] }),
  );
  const fixture = TestBed.createComponent(DocumentsSection);
  fixture.componentRef.setInput('kbId', 'kb-1');
  fixture.componentRef.setInput('kbActive', opts.kbActive ?? true);
  const http = TestBed.inject(HttpTestingController);
  await settle(fixture);
  http.expectOne((r) => r.url === LIST).flush(makePage(items));
  await settle(fixture);
  return { fixture, http, el: fixture.nativeElement as HTMLElement };
}

function choose(el: HTMLElement, file: File): void {
  const input = el.querySelector<HTMLInputElement>('input[type="file"]');
  if (!input) throw new Error('no file input');
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  input.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('DocumentsSection', () => {
  it('lists the documents with type, size and processing state as text, linked to their page', async () => {
    const { el } = await setup([
      makeDoc(),
      makeDoc({ documentId: 'doc-2', fileName: 'Notes.md', currentVersion: makeVersion({ mimeType: 'text/markdown', processingStatus: 'FAILED', errorCode: 'EXTRACTION_FAILED', sizeBytes: 100 }) }),
    ]);
    const rows = el.querySelectorAll('tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0].querySelector('a')?.getAttribute('href')).toBe('/documents/doc-1');
    expect(rows[0].textContent).toContain('PDF');
    expect(rows[0].textContent).toContain('2.0 KB');
    expect(rows[0].querySelector('.badge')?.textContent?.trim()).toBe('Ready');
    expect(rows[1].textContent).toContain('Markdown');
    expect(rows[1].querySelector('.badge')?.textContent?.trim()).toBe('Failed');
  });

  it('shows an archived document with its badge', async () => {
    const { el } = await setup([makeDoc({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z' })]);
    expect(el.textContent).toContain('Archived');
  });

  it('invites managers to upload the first document and tells readers there are none', async () => {
    const managers = await setup([]);
    expect(managers.el.textContent).toContain('Upload the first document');
    TestBed.resetTestingModule();
    const readers = await setup([], { permissions: ['TENANT_KB_READ', 'TENANT_DOC_READ'] });
    expect(readers.el.textContent).toContain('This knowledge base has no documents.');
    expect(buttonByText(readers.el, 'Upload document')).toBeUndefined();
  });

  it('shows no upload button and a note when the knowledge base is archived', async () => {
    const { el } = await setup([makeDoc()], { kbActive: false });
    expect(buttonByText(el, 'Upload document')).toBeUndefined();
    expect(el.textContent).toContain('archived');
  });

  it('asks for no data without permission to read documents', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(SessionService).user.set(makeSessionUser({ permissions: ['TENANT_KB_READ'] }));
    const fixture = TestBed.createComponent(DocumentsSection);
    fixture.componentRef.setInput('kbId', 'kb-1');
    await settle(fixture);
    TestBed.inject(HttpTestingController).expectNone((r) => r.url === LIST);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('You do not have permission');
  });

  it('uploads the chosen file, confirms it and reloads the list', async () => {
    const { fixture, http, el } = await setup([]);
    choose(el, new File(['hello'], 'notes.txt', { type: 'text/plain' }));
    await settle(fixture);
    const req = http.expectOne(LIST);
    expect(req.request.method).toBe('POST');
    expect((req.request.body as FormData).get('file')).toBeInstanceOf(File);
    expect(buttonByText(el, 'Uploading…')?.disabled).toBe(true);
    req.flush(makeDoc({ fileName: 'notes.txt' }));
    await settle(fixture);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('notes.txt');
    http.expectOne((r) => r.url === LIST && r.method === 'GET').flush(makePage([makeDoc({ fileName: 'notes.txt' })]));
    await settle(fixture);
    expect(el.textContent).toContain('notes.txt');
  });

  it('refuses an unsupported file without sending anything', async () => {
    const { fixture, http, el } = await setup([]);
    choose(el, new File(['MZ'], 'tool.exe'));
    await settle(fixture);
    http.expectNone(LIST);
    expect(el.querySelector('.banner')?.textContent).toContain('Only PDF');
  });

  it('shows the server reason when an upload is refused', async () => {
    const { fixture, http, el } = await setup([]);
    choose(el, new File(['same'], 'copy.txt'));
    await settle(fixture);
    http.expectOne(LIST).flush(apiError('DOCUMENT_DUPLICATE'), { status: 409, statusText: 'Conflict' });
    await settle(fixture);
    expect(el.querySelector('.banner')?.textContent).toContain('Duplicate content');
    expect(el.querySelector('.banner')?.textContent).toContain('trace-123');
    expect(buttonByText(el, 'Upload document')?.disabled).toBe(false);
  });

  it('filters by status and goes back to the first page', async () => {
    const { fixture, http, el } = await setup();
    const select = el.querySelector<HTMLSelectElement>('#d-status');
    if (!select) throw new Error('no status filter');
    select.value = 'ALL';
    select.dispatchEvent(new Event('change', { bubbles: true }));
    await settle(fixture);
    const req = http.expectOne((r) => r.url === LIST);
    expect(req.request.params.get('status')).toBe('ALL');
    expect(req.request.params.get('page')).toBe('0');
    req.flush(makePage([makeDoc()]));
  });

  it('shows an error with a retry button when the list cannot be loaded', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(SessionService).user.set(makeSessionUser());
    const fixture = TestBed.createComponent(DocumentsSection);
    fixture.componentRef.setInput('kbId', 'kb-1');
    const http = TestBed.inject(HttpTestingController);
    await settle(fixture);
    http.expectOne((r) => r.url === LIST).flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(fixture);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('Something went wrong');
    buttonByText(el, 'Try again')?.click();
    await settle(fixture);
    http.expectOne((r) => r.url === LIST).flush(makePage([makeDoc()]));
  });

  it('asks the server again in a few seconds while a document is still being processed, and stops when all are done', async () => {
    const spy = vi.spyOn(globalThis, 'setTimeout');
    const waiting = await setup([makeDoc({ currentVersion: makeVersion({ processingStatus: 'QUEUED' }) })]);
    expect(waiting.el.textContent).toContain('Waiting to be processed');
    expect(spy.mock.calls.some((c) => c[1] === 3000)).toBe(true);
    spy.mockClear();
    TestBed.resetTestingModule();
    await setup([makeDoc()]);
    expect(spy.mock.calls.some((c) => c[1] === 3000)).toBe(false);
    spy.mockRestore();
  });
});
