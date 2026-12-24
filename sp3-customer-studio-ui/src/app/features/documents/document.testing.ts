import { DocumentDetail, DocumentItem, DocumentVersion, IngestionJob } from './document.models';

export function makeVersion(overrides: Partial<DocumentVersion> = {}): DocumentVersion {
  return {
    versionId: 'ver-1',
    versionNumber: 1,
    originalFileName: 'Manual.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 2048,
    checksumSha256: 'a'.repeat(64),
    scanStatus: 'NOT_SCANNED',
    processingStatus: 'READY',
    errorCode: null,
    pageCount: 3,
    chunkCount: 12,
    createdAt: '2026-12-02T10:00:00Z',
    ...overrides,
  };
}

export function makeDoc(overrides: Partial<DocumentItem> = {}): DocumentItem {
  return {
    documentId: 'doc-1',
    knowledgeBaseId: 'kb-1',
    fileName: 'Manual.pdf',
    status: 'ACTIVE',
    accessMode: 'TENANT',
    currentVersion: makeVersion(),
    createdAt: '2026-12-02T10:00:00Z',
    updatedAt: '2026-12-02T11:00:00Z',
    archivedAt: null,
    version: 1,
    ...overrides,
  };
}

export function makeJob(overrides: Partial<IngestionJob> = {}): IngestionJob {
  return {
    jobId: 'job-1',
    versionNumber: 1,
    status: 'SUCCEEDED',
    attemptCount: 1,
    maxAttempts: 3,
    errorCode: null,
    createdAt: '2026-12-02T10:00:00Z',
    finishedAt: '2026-12-02T10:00:05Z',
    ...overrides,
  };
}

export function makeDetail(overrides: Partial<DocumentDetail> = {}): DocumentDetail {
  const document = overrides.document ?? makeDoc();
  return {
    document,
    versions: document.currentVersion ? [document.currentVersion] : [],
    ingestionHistory: [makeJob()],
    ...overrides,
  };
}
