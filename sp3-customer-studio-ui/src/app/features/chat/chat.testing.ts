import { AvailableAssistant, ChatMessage, ChatResponse, ConversationDetail, ConversationSummary } from './chat.models';

export function makeAvailable(overrides: Partial<AvailableAssistant> = {}): AvailableAssistant {
  return { assistantId: 'as-1', name: 'HR helper', description: 'Answers HR questions.', ready: true, ...overrides };
}

export function makeConversation(overrides: Partial<ConversationSummary> = {}): ConversationSummary {
  return {
    conversationId: 'c-1',
    assistantId: 'as-1',
    assistantName: 'HR helper',
    title: 'How many days off?',
    createdAt: '2026-12-20T10:00:00Z',
    lastMessageAt: '2026-12-20T10:05:00Z',
    version: 0,
    ...overrides,
  };
}

export function makeQuestion(overrides: Partial<ChatMessage> = {}): ChatMessage {
  return {
    messageId: 'm-q1',
    role: 'USER',
    content: 'How many days off?',
    status: 'COMPLETED',
    answerStatus: null,
    errorCode: null,
    assistantVersion: null,
    createdAt: '2026-12-20T10:00:00Z',
    sources: [],
    feedback: null,
    ...overrides,
  };
}

export function makeAnswer(overrides: Partial<ChatMessage> = {}): ChatMessage {
  return {
    messageId: 'm-a1',
    role: 'ASSISTANT',
    content: 'You have 25 days.',
    status: 'COMPLETED',
    answerStatus: 'GROUNDED',
    errorCode: null,
    assistantVersion: 1,
    createdAt: '2026-12-20T10:00:05Z',
    sources: [{ rank: 1, documentId: 'd-1', documentName: 'Handbook.pdf', accessible: true, documentVersion: 1, pageNumber: 4, section: 'Leave' }],
    feedback: null,
    ...overrides,
  };
}

export function makeDetail(overrides: Partial<ConversationDetail> = {}): ConversationDetail {
  return {
    conversationId: 'c-1',
    assistantId: 'as-1',
    assistantName: 'HR helper',
    title: 'How many days off?',
    createdAt: '2026-12-20T10:00:00Z',
    lastMessageAt: '2026-12-20T10:05:00Z',
    version: 0,
    messages: [makeQuestion(), makeAnswer()],
    ...overrides,
  };
}

export function makeChatResponse(overrides: Partial<ChatResponse> = {}): ChatResponse {
  return {
    conversationId: 'c-1',
    messageId: 'm-a1',
    answer: 'You have 25 days.',
    answerStatus: 'GROUNDED',
    errorCode: null,
    sources: [],
    usage: { inputTokens: 10, outputTokens: 5 },
    traceId: 'trace-1',
    ...overrides,
  };
}
