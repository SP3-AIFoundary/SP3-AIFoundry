/** Mirrors the knowledge-base API (sp3-documentation/EPIC-04-backend-knowledge-bases.md). */
export type KbStatus = 'ACTIVE' | 'ARCHIVED';
export type KbStatusFilter = KbStatus | 'ALL';

export interface KnowledgeBase {
  knowledgeBaseId: string;
  name: string;
  description: string | null;
  status: KbStatus;
  createdAt: string;
  updatedAt: string;
  archivedAt: string | null;
  /** Sent back as If-Match on every change. */
  version: number;
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface KbListParams {
  page: number;
  size: number;
  status: KbStatusFilter;
  q?: string;
}

export interface CreateKbBody {
  name: string;
  description?: string;
}

/** Omitted fields stay unchanged; an empty description clears it. */
export interface UpdateKbBody {
  name?: string;
  description?: string;
}

/** Mirrors the embedding endpoints (sp3-documentation/EPIC-06-backend-embeddings.md). */
export interface EmbeddingModelInfo {
  modelId: string;
  displayName: string;
  providerCode: string;
  dimensions: number;
}

export interface EmbeddingStatus {
  embeddingModel: EmbeddingModelInfo | null;
  modelChosen: boolean;
  /** The chosen model or its provider was disabled since; documents cannot be indexed until it is enabled again. */
  modelUnavailable: boolean;
  documentsIndexed: number;
  documentsWaiting: number;
  documentsProcessing: number;
  documentsFailed: number;
  /** The knowledge base version; sent back as If-Match. */
  version: number;
}

/** An entry of GET /api/v1/models?purpose=EMBEDDING. */
export interface EmbeddingModelOption {
  modelId: string;
  provider: string;
  displayName: string;
  embeddingDimensions: number | null;
}
