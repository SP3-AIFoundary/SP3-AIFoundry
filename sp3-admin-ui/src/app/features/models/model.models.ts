/** Mirrors the model management API (sp3-documentation/EPIC-03-backend-registry.md). */
export type ProviderStatus = 'ACTIVE' | 'DISABLED';
export type ModelStatus = 'ACTIVE' | 'DISABLED';
export type ModelPurpose = 'CHAT' | 'EMBEDDING';

export interface ModelProvider {
  providerId: string;
  code: string;
  name: string;
  status: ProviderStatus;
  connectTimeoutMs: number;
  readTimeoutMs: number;
  maxRetries: number;
  breakerFailureRatePercent: number;
  breakerOpenSeconds: number;
  approved: boolean;
  approvedBy: string | null;
  approvedAt: string | null;
  approvalNote: string | null;
  secretConfigured: boolean;
  /** The NAME of a secret (never its value). Null when none is set. */
  secretReference: string | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface CreateProviderBody {
  code: string;
  name: string;
}

export interface UpdateProviderBody {
  name?: string;
  connectTimeoutMs?: number;
  readTimeoutMs?: number;
  maxRetries?: number;
  breakerFailureRatePercent?: number;
  breakerOpenSeconds?: number;
}

export interface CatalogModel {
  modelId: string;
  providerId: string;
  providerCode: string;
  modelCode: string;
  displayName: string;
  status: ModelStatus;
  supportsChat: boolean;
  supportsEmbedding: boolean;
  supportsStreaming: boolean;
  supportsStructuredOutput: boolean;
  contextWindowTokens: number | null;
  maxOutputTokens: number | null;
  embeddingDimensions: number | null;
  inputPricePerMillion: number | null;
  outputPricePerMillion: number | null;
  priceCurrency: string | null;
  priceAsOf: string | null;
  notes: string | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface CreateModelBody {
  providerId: string;
  modelCode: string;
  displayName: string;
  supportsChat: boolean;
  supportsEmbedding: boolean;
  supportsStreaming: boolean;
  supportsStructuredOutput: boolean;
  contextWindowTokens?: number;
  maxOutputTokens?: number;
  embeddingDimensions?: number;
  notes?: string;
}

export interface PriceBody {
  inputPricePerMillion: number | null;
  outputPricePerMillion: number | null;
  currency: string | null;
  asOf: string | null;
}

export interface ModelListParams {
  page: number;
  size: number;
  providerId?: string;
  status?: ModelStatus;
  purpose?: ModelPurpose;
  q?: string;
}

export interface TenantModelAccess {
  configId: string;
  modelId: string;
  providerCode: string;
  modelCode: string;
  displayName: string;
  purpose: ModelPurpose;
  enabled: boolean;
  updatedAt: string;
  version: number;
}

export interface ConnectionTestResult {
  ok: boolean;
  errorCode: string | null;
  latencyMs: number;
  inputTokens: number | null;
  outputTokens: number | null;
  providerCode: string;
  modelCode: string;
}
