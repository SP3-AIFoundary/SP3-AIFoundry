import { CatalogModel, ModelProvider, TenantModelAccess } from './model.models';

/** Test fixtures for the model screens. */
export function makeProvider(o: Partial<ModelProvider> = {}): ModelProvider {
  return {
    providerId: 'p1',
    code: 'OPENAI',
    name: 'OpenAI',
    status: 'DISABLED',
    connectTimeoutMs: 5000,
    readTimeoutMs: 60000,
    maxRetries: 2,
    breakerFailureRatePercent: 50,
    breakerOpenSeconds: 30,
    approved: false,
    approvedBy: null,
    approvedAt: null,
    approvalNote: null,
    secretConfigured: false,
    secretReference: null,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    version: 3,
    ...o,
  };
}

export function makeModel(o: Partial<CatalogModel> = {}): CatalogModel {
  return {
    modelId: 'm1',
    providerId: 'p1',
    providerCode: 'OPENAI',
    modelCode: 'chat-model-1',
    displayName: 'Chat Model One',
    status: 'DISABLED',
    supportsChat: true,
    supportsEmbedding: false,
    supportsStreaming: true,
    supportsStructuredOutput: false,
    contextWindowTokens: 128000,
    maxOutputTokens: 4096,
    embeddingDimensions: null,
    inputPricePerMillion: null,
    outputPricePerMillion: null,
    priceCurrency: null,
    priceAsOf: null,
    notes: null,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    version: 1,
    ...o,
  };
}

export function makeAccess(o: Partial<TenantModelAccess> = {}): TenantModelAccess {
  return {
    configId: 'c1',
    modelId: 'm1',
    providerCode: 'OPENAI',
    modelCode: 'chat-model-1',
    displayName: 'Chat Model One',
    purpose: 'CHAT',
    enabled: true,
    updatedAt: '2026-12-02T10:00:00Z',
    version: 0,
    ...o,
  };
}
