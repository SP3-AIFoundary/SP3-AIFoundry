import { ApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { quotaProblemView } from '../../core/api/quota-problem';
import { ChatSource } from './chat.models';

/**
 * The longest question the screen accepts. The server's own limit is authoritative (4000 characters, but retrieval allows 2000
 * until sp3.retrieval.max-query-chars is raised), so this is the safe common value.
 */
export const MAX_QUESTION_CHARS = 2000;
export const MAX_COMMENT_CHARS = 1000;
export const MAX_TITLE_CHARS = 100;
export const SOURCE_GONE = 'A source you can no longer access';

/** Wording for the EPIC-09 codes. {@code stale} means: reload to see the current state. */
export function chatProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  const e = (heading: string, message: string, stale = false): ProblemView & { stale: boolean } => ({ kind: 'error', heading, message, stale });
  switch (problem.code) {
    case 'ASSISTANT_NOT_FOUND':
      return e('Assistant not available', 'This assistant is not available to you any more. You can still read your earlier conversations with it.');
    case 'ASSISTANT_NOT_READY':
      return e('Assistant cannot answer right now', 'Ask the person who manages this assistant to check its settings.');
    case 'CONVERSATION_NOT_FOUND':
      return e('Conversation not found', 'This conversation does not exist any more.', true);
    case 'MESSAGE_NOT_FOUND':
      return e('Message not found', 'This message does not exist any more.', true);
    case 'ANSWER_IN_PROGRESS':
      return e('Still answering', 'The previous question of this conversation is still being answered. Wait a moment and try again.', true);
    case 'CONVERSATION_FULL':
      return e('Conversation is full', 'This conversation has reached its limit. Start a new conversation to keep asking.');
    case 'ANSWER_NOT_RETRYABLE':
      return e('Cannot try again', 'Only the last answer of a conversation can be tried again, and only when it failed.', true);
    case 'ANSWER_NOT_PENDING':
      return e('Answer no longer waiting', 'This answer was stopped. Reload the conversation.', true);
    case 'FEEDBACK_NOT_ALLOWED':
      return e('Cannot rate this', 'Only answers that were completed can be rated.');
    case 'CONVERSATION_VERSION_CONFLICT':
      return e('Changed elsewhere', 'This conversation was changed. Reload it and try again.', true);
    case 'TENANT_CLOSED':
      return e('Account closed', 'Your organisation\u2019s account is closed.');
    default:
      return { ...(quotaProblemView(problem) ?? describeProblem(problem)), stale: false };
  }
}

/** What a failed answer says. The codes come from the server and carry no document or question text. */
export function errorText(code: string | null): string {
  switch (code) {
    case 'EMBEDDING_NOT_CONFIGURED':
    case 'MODEL_NOT_CONFIGURED':
      return 'This assistant is not set up correctly right now. Ask your administrator to check its models and credentials.';
    case 'EMBEDDING_UNAVAILABLE':
    case 'MODEL_UNAVAILABLE':
      return 'The answering service did not respond. Try again in a moment.';
    case 'MODEL_RESPONSE_INVALID':
      return 'The assistant gave a reply that could not be used. Try again.';
    case 'ANSWER_TIMED_OUT':
      return 'The answer took too long and was stopped. Try again.';
    default:
      return 'The answer could not be completed. Try again.';
  }
}

/** A short note under an answer that is not fully grounded. */
export function statusNote(status: string | null): string | null {
  switch (status) {
    case 'PARTIAL':
      return 'Only part of your question is covered by the documents.';
    case 'INSUFFICIENT_EVIDENCE':
      return 'No supporting passage was found in the documents you may read, so no answer was attempted.';
    default:
      return null;
  }
}

/** The name of a source, or the fixed sentence when the reader has lost access to the document. */
export function sourceName(source: ChatSource): string {
  return source.accessible && source.documentName ? source.documentName : SOURCE_GONE;
}

/** ", page 4, Error E-105" or "". */
export function sourceWhere(source: ChatSource): string {
  const parts: string[] = [];
  if (source.pageNumber !== null) parts.push(`page ${source.pageNumber}`);
  if (source.section) parts.push(source.section);
  return parts.length === 0 ? '' : ', ' + parts.join(', ');
}

/** First server message for a field, if the API reported one. */
export function fieldMessage(problem: ApiProblem | null, field: string): string | null {
  return problem?.details.find((d) => d.field === field)?.message ?? null;
}
