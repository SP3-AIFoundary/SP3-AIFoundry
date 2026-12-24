import { Page } from '../knowledge/knowledge.models';

/** Mirrors the document API (sp3-documentation/EPIC-05-backend-documents.md). */
export type DocumentStatus = 'ACTIVE' | 'ARCHIVED';
export type DocumentStatusFilter = DocumentStatus | 'ALL';
export type ProcessingStatus = 'UPLOADED' | 'QUEUED' | 'PROCESSING' | 'READY' | 'INDEXED' | 'FAILED';
export type ScanStatus = 'NOT_SCANNED' | 'CLEAN' | 'INFECTED';
export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';

export interface DocumentVersion {
  versionId: string;
  versionNumber: number;
  originalFileName: string;
  mimeType: string;
  sizeBytes: number;
  checksumSha256: string;
  scanStatus: ScanStatus;
  processingStatus: ProcessingStatus;
  errorCode: string | null;
  pageCount: number | null;
  chunkCount: number | null;
  createdAt: string;
}

export interface DocumentItem {
  documentId: string;
  knowledgeBaseId: string;
  fileName: string;
  status: DocumentStatus;
  /** TENANT = everyone in the organisation; RESTRICTED = only people and departments on the access list (EPIC-07). */
  accessMode: 'TENANT' | 'RESTRICTED';
  currentVersion: DocumentVersion | null;
  createdAt: string;
  updatedAt: string;
  archivedAt: string | null;
  /** Sent back as If-Match on archive and restore. */
  version: number;
}

export interface IngestionJob {
  jobId: string;
  versionNumber: number;
  status: JobStatus;
  attemptCount: number;
  maxAttempts: number;
  errorCode: string | null;
  createdAt: string;
  finishedAt: string | null;
}

export interface DocumentDetail {
  document: DocumentItem;
  versions: DocumentVersion[];
  ingestionHistory: IngestionJob[];
}

export interface DocListParams {
  page: number;
  size: number;
  status: DocumentStatusFilter;
  q?: string;
}

export type DocumentPage = Page<DocumentItem>;
