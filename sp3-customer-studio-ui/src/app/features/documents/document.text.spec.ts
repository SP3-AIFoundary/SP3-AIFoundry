import { ApiProblem } from '../../core/api/api-problem';
import { checkFile, documentProblemView, errorCodeText, formatBytes, isInProgress, MAX_FILE_BYTES, typeLabel } from './document.text';

describe('document text helpers', () => {
  it('checks the file before it is sent', () => {
    expect(checkFile({ name: 'Manual.PDF', size: 10 })).toBeNull();
    expect(checkFile({ name: 'notes.md', size: 10 })).toBeNull();
    expect(checkFile({ name: 'notes.markdown', size: 10 })).toBeNull();
    expect(checkFile({ name: 'a.docx', size: MAX_FILE_BYTES })).toBeNull();
    expect(checkFile({ name: 'tool.exe', size: 10 })).toContain('Only PDF');
    expect(checkFile({ name: 'noextension', size: 10 })).toContain('Only PDF');
    expect(checkFile({ name: 'a.pdf', size: 0 })).toContain('empty');
    expect(checkFile({ name: 'a.pdf', size: MAX_FILE_BYTES + 1 })).toContain('limit');
  });

  it('formats sizes', () => {
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
    expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB');
  });

  it('knows which states still need the server', () => {
    expect(isInProgress('UPLOADED')).toBe(true);
    expect(isInProgress('QUEUED')).toBe(true);
    expect(isInProgress('PROCESSING')).toBe(true);
    expect(isInProgress('READY')).toBe(false);
    expect(isInProgress('FAILED')).toBe(false);
    expect(isInProgress(null)).toBe(false);
  });

  it('names types and gives a reason for every processing code', () => {
    expect(typeLabel('application/pdf')).toBe('PDF');
    expect(typeLabel('application/vnd.openxmlformats-officedocument.wordprocessingml.document')).toBe('Word (DOCX)');
    expect(typeLabel('something/else')).toBe('Unknown');
    expect(errorCodeText(null)).toBe('');
    expect(errorCodeText('NO_TEXT_EXTRACTED')).toContain('Scanned');
    expect(errorCodeText('EXTRACTION_FAILED')).toContain('could not be read');
    expect(errorCodeText('SOMETHING_NEW')).toBe('Processing failed.');
  });

  it('words the document error codes and flags the ones that mean "reload"', () => {
    const problem = (code: string, status = 409) => new ApiProblem(status, code, 'server text', 't-1', []);
    expect(documentProblemView(problem('DOCUMENT_DUPLICATE')).heading).toBe('Duplicate content');
    expect(documentProblemView(problem('DOCUMENT_NAME_CONFLICT')).message).toContain('new version');
    expect(documentProblemView(problem('DOCUMENT_QUOTA_EXCEEDED')).heading).toBe('Limit reached');
    expect(documentProblemView(problem('UNSUPPORTED_FILE_TYPE', 400)).heading).toBe('File type not supported');
    expect(documentProblemView(problem('FILE_TOO_LARGE', 413)).heading).toBe('File too large');
    expect(documentProblemView(problem('KB_ARCHIVED')).heading).toBe('Knowledge base archived');
    expect(documentProblemView(problem('STORAGE_NOT_CONFIGURED', 503)).heading).toBe('Uploads unavailable');
    for (const code of ['DOCUMENT_VERSION_CONFLICT', 'DOCUMENT_ALREADY_ARCHIVED', 'DOCUMENT_NOT_ARCHIVED', 'DOCUMENT_ARCHIVED', 'DOCUMENT_NOT_RETRYABLE']) {
      expect(documentProblemView(problem(code)).stale).toBe(true);
    }
    expect(documentProblemView(problem('DOCUMENT_DUPLICATE')).stale).toBe(false);
    // codes without their own wording fall back to the generic view
    expect(documentProblemView(new ApiProblem(500, 'INTERNAL_ERROR', '', 't-1', [])).heading).toBe('Something went wrong');
  });
});
