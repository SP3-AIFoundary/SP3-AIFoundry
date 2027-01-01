import { ApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { quotaProblemView } from '../../core/api/quota-problem';
import { DocumentStatus, DocumentStatusFilter, JobStatus, ProcessingStatus } from './document.models';

/** Client-side mirrors of the upload rules, for fast feedback only. The server is authoritative. */
export const ALLOWED_EXTENSIONS: readonly string[] = ['pdf', 'docx', 'txt', 'md', 'markdown'];
export const ACCEPT_ATTRIBUTE = '.pdf,.docx,.txt,.md,.markdown';
export const MAX_FILE_BYTES = 25 * 1024 * 1024;

export const DOC_STATUSES: readonly DocumentStatusFilter[] = ['ACTIVE', 'ARCHIVED', 'ALL'];
export const DOC_FILTER_LABEL: Record<DocumentStatusFilter, string> = { ACTIVE: 'Active', ARCHIVED: 'Archived', ALL: 'All' };
export const DOC_STATUS_LABEL: Record<DocumentStatus, string> = { ACTIVE: 'Active', ARCHIVED: 'Archived' };

export const PROCESSING_LABEL: Record<ProcessingStatus, string> = {
  UPLOADED: 'Uploaded',
  QUEUED: 'Waiting to be processed',
  PROCESSING: 'Processing',
  READY: 'Ready',
  INDEXED: 'Indexed',
  FAILED: 'Failed',
};

export const JOB_LABEL: Record<JobStatus, string> = {
  QUEUED: 'Waiting',
  RUNNING: 'Running',
  SUCCEEDED: 'Succeeded',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled',
};

export const TYPE_LABEL: Record<string, string> = {
  'application/pdf': 'PDF',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document': 'Word (DOCX)',
  'text/plain': 'Text',
  'text/markdown': 'Markdown',
};

/** True while the server still has work to do on the version, so the page keeps refreshing. */
export function isInProgress(status: ProcessingStatus | null | undefined): boolean {
  return status === 'UPLOADED' || status === 'QUEUED' || status === 'PROCESSING';
}

/** True when the text is ready but the document is not searchable yet: it waits for its embeddings. */
export function isAwaitingIndex(status: ProcessingStatus | null | undefined): boolean {
  return status === 'READY';
}

export function typeLabel(mimeType: string): string {
  return TYPE_LABEL[mimeType] ?? 'Unknown';
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/** Checks a chosen file before it is sent. Returns a message, or null when the file looks acceptable. */
export function checkFile(file: { name: string; size: number }): string | null {
  const dot = file.name.lastIndexOf('.');
  const extension = dot < 0 ? '' : file.name.slice(dot + 1).toLowerCase();
  if (!ALLOWED_EXTENSIONS.includes(extension)) {
    return 'Only PDF, DOCX, text (.txt) and Markdown (.md) files can be uploaded.';
  }
  if (file.size === 0) {
    return 'This file is empty.';
  }
  if (file.size > MAX_FILE_BYTES) {
    return `This file is ${formatBytes(file.size)}. The limit is ${formatBytes(MAX_FILE_BYTES)}.`;
  }
  return null;
}

/** Plain-language reasons for the codes the processing step can leave on a version. */
export const ERROR_CODE_TEXT: Record<string, string> = {
  NO_TEXT_EXTRACTED: 'No text could be read from this file. Scanned documents and images are not supported.',
  EXTRACTION_FAILED: 'The file could not be read. It may be damaged, password-protected or not what its extension says.',
  STORAGE_READ_FAILED: 'The stored file could not be read. Try again later.',
  PROCESSING_ERROR: 'An unexpected error stopped the processing. Try again later.',
  MAX_ATTEMPTS_EXCEEDED: 'Processing was interrupted too many times. Try again.',
  EMBEDDING_NOT_CONFIGURED: 'The document could not be indexed because the embedding model is not available. Ask your administrator, then try again.',
  QUOTA_EXCEEDED: 'The document could not be indexed because the monthly embedding allowance of your plan is used up. Try again next month or ask your administrator.',
  SUBSCRIPTION_SUSPENDED: 'The document could not be indexed because your subscription is suspended. Contact your administrator, then retry.',
  EMBEDDING_FAILED: 'The document could not be indexed. Try again later.',
  EMBEDDING_DIMENSION_MISMATCH: 'The embedding model returned vectors of an unexpected size. Ask your administrator.',
};

export function errorCodeText(code: string | null): string {
  if (!code) return '';
  return ERROR_CODE_TEXT[code] ?? 'Processing failed.';
}

const STALE_CODES = ['DOCUMENT_VERSION_CONFLICT', 'DOCUMENT_ALREADY_ARCHIVED', 'DOCUMENT_NOT_ARCHIVED', 'DOCUMENT_ARCHIVED', 'DOCUMENT_NOT_RETRYABLE'];

/** Wording for the document codes. `stale` means: reload to see the current state. */
export function documentProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  const stale = STALE_CODES.includes(problem.code);
  switch (problem.code) {
    case 'DOCUMENT_VERSION_CONFLICT':
      return { kind: 'error', heading: 'Changed by someone else', message: 'This document was changed by someone else. Reload it to see the latest version, then try again.', stale };
    case 'DOCUMENT_ALREADY_ARCHIVED':
    case 'DOCUMENT_NOT_ARCHIVED':
      return { kind: 'error', heading: 'Already changed', message: 'Someone else has already changed the status of this document. Reload to see its current state.', stale };
    case 'LEGAL_HOLD_ACTIVE':
      return { kind: 'error', heading: 'Legal hold active', message: 'A legal hold is active, so nothing can be permanently deleted until it is lifted.', stale: false };
    case 'DOCUMENT_ARCHIVED':
      return { kind: 'error', heading: 'Archived', message: 'This document is archived. Restore it first.', stale };
    case 'DOCUMENT_NOT_RETRYABLE':
      return { kind: 'error', heading: 'Cannot retry', message: 'Only a document whose processing failed can be retried. Reload to see its current state.', stale };
    case 'DOCUMENT_NAME_CONFLICT':
      return { kind: 'error', heading: 'Name already used', message: 'A document with this file name already exists in the knowledge base. To replace its content, open that document and upload a new version.', stale };
    case 'DOCUMENT_DUPLICATE':
      return { kind: 'error', heading: 'Duplicate content', message: 'A document with identical content already exists in this knowledge base.', stale };
    case 'UNSUPPORTED_FILE_TYPE':
      return { kind: 'error', heading: 'File type not supported', message: 'Only PDF, DOCX, text (.txt) and Markdown (.md) files are supported, and the content must match the file extension.', stale };
    case 'FILE_TOO_LARGE':
      return { kind: 'error', heading: 'File too large', message: 'The file is larger than the allowed size.', stale };
    case 'MALWARE_DETECTED':
      return { kind: 'error', heading: 'File rejected', message: 'The file was rejected by the virus scan.', stale };
    case 'KB_ARCHIVED':
      return { kind: 'error', heading: 'Knowledge base archived', message: 'Documents cannot be added to an archived knowledge base. Restore it first.', stale };
    case 'TENANT_NOT_ACTIVE':
      return { kind: 'error', heading: 'Account not active', message: 'Documents can only be changed while your organisation\u2019s account is active.', stale };
    case 'STORAGE_NOT_CONFIGURED':
    case 'STORAGE_UNAVAILABLE':
      return { kind: 'error', heading: 'Uploads unavailable', message: 'Document storage is not available right now. Try again later or contact your administrator.', stale };
    default:
      return { ...(quotaProblemView(problem) ?? describeProblem(problem)), stale };
  }
}

export const SCAN_LABEL: Record<string, string> = { NOT_SCANNED: 'Not scanned', CLEAN: 'Clean', INFECTED: 'Infected' };

/** How often a page with unfinished documents asks the server again. */
export const POLL_MILLIS = 3000;
