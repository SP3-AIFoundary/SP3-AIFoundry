/** Mirrors the chat API (sp3-documentation/EPIC-09-backend-chat.md). */
export type AnswerStatus = 'GROUNDED' | 'PARTIAL' | 'INSUFFICIENT_EVIDENCE' | 'ERROR';
export type MessageRole = 'USER' | 'ASSISTANT';
export type MessageState = 'PENDING' | 'COMPLETED' | 'FAILED';
export type Rating = 'UP' | 'DOWN';

/** An assistant the signed-in user may use. {@code ready} is false while its live version needs attention. */
export interface AvailableAssistant {
  assistantId: string;
  name: string;
  description: string | null;
  ready: boolean;
}

/** {@code documentName} is null and {@code accessible} false when the reader may no longer read the document. */
export interface ChatSource {
  rank: number;
  documentId: string;
  documentName: string | null;
  accessible: boolean;
  documentVersion: number;
  pageNumber: number | null;
  section: string | null;
}

export interface ChatResponse {
  conversationId: string;
  messageId: string;
  answer: string | null;
  answerStatus: AnswerStatus;
  errorCode: string | null;
  sources: ChatSource[];
  usage: { inputTokens: number | null; outputTokens: number | null } | null;
  traceId: string;
}

export interface ConversationSummary {
  conversationId: string;
  assistantId: string;
  assistantName: string | null;
  title: string;
  createdAt: string;
  lastMessageAt: string;
  /** Sent back as If-Match when renaming. */
  version: number;
}

export interface Feedback {
  rating: Rating;
  comment: string | null;
  updatedAt: string;
}

export interface ChatMessage {
  messageId: string;
  role: MessageRole;
  content: string;
  status: MessageState;
  answerStatus: AnswerStatus | null;
  errorCode: string | null;
  assistantVersion: number | null;
  createdAt: string;
  sources: ChatSource[];
  feedback: Feedback | null;
}

export interface ConversationDetail {
  conversationId: string;
  assistantId: string;
  assistantName: string | null;
  title: string;
  createdAt: string;
  lastMessageAt: string;
  version: number;
  messages: ChatMessage[];
}
