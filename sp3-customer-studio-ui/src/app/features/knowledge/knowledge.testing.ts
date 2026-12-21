import { KnowledgeBase } from './knowledge.models';

export function makeKb(overrides: Partial<KnowledgeBase> = {}): KnowledgeBase {
  return {
    knowledgeBaseId: 'kb-1',
    name: 'Product handbook',
    description: 'Everything about the product.',
    status: 'ACTIVE',
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-02T10:00:00Z',
    archivedAt: null,
    version: 0,
    ...overrides,
  };
}
