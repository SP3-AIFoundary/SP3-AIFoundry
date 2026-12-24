import { AssistantDetail, AssistantSummary, AssistantVersion } from './assistant.models';

export function makeSummary(overrides: Partial<AssistantSummary> = {}): AssistantSummary {
  return {
    assistantId: 'as-1',
    name: 'HR helper',
    description: 'Answers HR questions.',
    status: 'PUBLISHED',
    accessMode: 'ALL',
    currentVersionNumber: 1,
    hasDraft: false,
    needsAttention: false,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-02T10:00:00Z',
    archivedAt: null,
    version: 3,
    ...overrides,
  };
}

export function makeVersion(overrides: Partial<AssistantVersion> = {}): AssistantVersion {
  return {
    versionId: 'v-1',
    versionNumber: 1,
    state: 'PUBLISHED',
    instructions: 'Answer politely.',
    model: { modelId: 'm-1', displayName: 'Chat One', providerCode: 'OPENAI', available: true },
    maxOutputTokens: null,
    temperature: 0.5,
    retrievalLimit: 8,
    minSimilarity: null,
    abstainMessage: null,
    knowledgeBases: [{ knowledgeBaseId: 'kb-1', name: 'Product handbook', status: 'ACTIVE' }],
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-02T10:00:00Z',
    publishedAt: '2026-12-02T10:00:00Z',
    ...overrides,
  };
}

export function makeDetail(overrides: Partial<AssistantDetail> = {}): AssistantDetail {
  return {
    summary: makeSummary(),
    published: makeVersion(),
    draft: null,
    draftIssues: [],
    publishedIssues: [],
    ...overrides,
  };
}
