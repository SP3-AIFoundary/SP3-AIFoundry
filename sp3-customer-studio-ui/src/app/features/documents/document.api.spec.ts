import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { DocumentApi } from './document.api';
import { makeDetail, makeDoc } from './document.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(DocumentApi), http: TestBed.inject(HttpTestingController) };
}

describe('DocumentApi', () => {
  it('lists the documents of a knowledge base with paging, status and trimmed search text', () => {
    const { api, http } = setup();
    api.list('kb-1', { page: 1, size: 50, status: 'ALL', q: '  man ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/knowledge-bases/kb-1/documents');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('page')).toBe('1');
    expect(req.request.params.get('size')).toBe('50');
    expect(req.request.params.get('status')).toBe('ALL');
    expect(req.request.params.get('q')).toBe('man');
    req.flush(makePage([makeDoc()]));
  });

  it('leaves the search parameter out when there is no text', () => {
    const { api, http } = setup();
    api.list('kb-1', { page: 0, size: 20, status: 'ACTIVE', q: ' ' }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/knowledge-bases/kb-1/documents');
    expect(req.request.params.has('q')).toBe(false);
    req.flush(makePage([]));
  });

  it('reads one document with its versions and history', () => {
    const { api, http } = setup();
    api.get('doc-1').subscribe();
    const req = http.expectOne('/api/v1/documents/doc-1');
    expect(req.request.method).toBe('GET');
    req.flush(makeDetail());
  });

  it('uploads as multipart form data under the part name "file" without setting a content type', () => {
    const { api, http } = setup();
    const file = new File(['hello'], 'notes.txt', { type: 'text/plain' });
    api.upload('kb-1', file).subscribe();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1/documents');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toBeInstanceOf(FormData);
    const sent = (req.request.body as FormData).get('file') as File;
    expect(sent.name).toBe('notes.txt');
    expect(req.request.headers.has('Content-Type')).toBe(false);
    expect(req.request.headers.has('If-Match')).toBe(false);
    req.flush(makeDoc());
  });

  it('uploads a new version to the document', () => {
    const { api, http } = setup();
    api.uploadVersion('doc-1', new File(['x'], 'v2.pdf')).subscribe();
    const req = http.expectOne('/api/v1/documents/doc-1/versions');
    expect(req.request.method).toBe('POST');
    expect((req.request.body as FormData).get('file')).toBeInstanceOf(File);
    req.flush(makeDoc());
  });

  it('retries without If-Match and archives and restores with the version as If-Match', () => {
    const { api, http } = setup();
    api.retry('doc-1').subscribe();
    const retry = http.expectOne('/api/v1/documents/doc-1/retry');
    expect(retry.request.method).toBe('POST');
    expect(retry.request.headers.has('If-Match')).toBe(false);
    retry.flush(makeDoc());

    api.archive('doc-1', 4).subscribe();
    const archive = http.expectOne('/api/v1/documents/doc-1/archive');
    expect(archive.request.headers.get('If-Match')).toBe('"4"');
    archive.flush(makeDoc());

    api.restore('doc-1', 5).subscribe();
    const restore = http.expectOne('/api/v1/documents/doc-1/restore');
    expect(restore.request.headers.get('If-Match')).toBe('"5"');
    restore.flush(makeDoc());
  });

  it('encodes ids placed in the path', () => {
    const { api, http } = setup();
    api.get('a/b c').subscribe();
    http.expectOne('/api/v1/documents/a%2Fb%20c').flush(makeDetail());
  });

  it('turns an error body into an ApiProblem', () => {
    const { api, http } = setup();
    let problem: unknown;
    api.upload('kb-1', new File(['x'], 'a.txt')).subscribe({ error: (e: unknown) => (problem = e) });
    http.expectOne('/api/v1/knowledge-bases/kb-1/documents').flush(apiError('DOCUMENT_DUPLICATE', 'dup'), { status: 409, statusText: 'Conflict' });
    expect(problem).toBeInstanceOf(ApiProblem);
    expect((problem as ApiProblem).code).toBe('DOCUMENT_DUPLICATE');
    expect((problem as ApiProblem).traceId).toBe('trace-123');
  });
});
