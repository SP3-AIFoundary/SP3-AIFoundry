import { ApiProblem } from '../../core/api/api-problem';
import { ChatSource } from './chat.models';
import { SOURCE_GONE, chatProblemView, errorText, fieldMessage, sourceName, sourceWhere, statusNote } from './chat.text';

const problem = (status: number, code: string, message = 'server text'): ApiProblem => new ApiProblem(status, code, message, 't-1', []);
const source = (overrides: Partial<ChatSource> = {}): ChatSource => ({
  rank: 1,
  documentId: 'd-1',
  documentName: 'Handbook.pdf',
  accessible: true,
  documentVersion: 1,
  pageNumber: null,
  section: null,
  ...overrides,
});

describe('chatProblemView', () => {
  it.each([
    ['ASSISTANT_NOT_FOUND', 'Assistant not available', false],
    ['ASSISTANT_NOT_READY', 'Assistant cannot answer right now', false],
    ['CONVERSATION_NOT_FOUND', 'Conversation not found', true],
    ['ANSWER_IN_PROGRESS', 'Still answering', true],
    ['CONVERSATION_FULL', 'Conversation is full', false],
    ['ANSWER_NOT_RETRYABLE', 'Cannot try again', true],
    ['FEEDBACK_NOT_ALLOWED', 'Cannot rate this', false],
    ['CONVERSATION_VERSION_CONFLICT', 'Changed elsewhere', true],
  ])('%s has its own wording (stale: %s)', (code, heading, stale) => {
    const view = chatProblemView(problem(409, code));
    expect(view.heading).toBe(heading);
    expect(view.stale).toBe(stale);
    expect(view.message).not.toContain('server text');
  });

  it('falls back to the shared wording, which hides server faults', () => {
    const view = chatProblemView(problem(500, 'INTERNAL', 'stack trace'));
    expect(view.heading).toBe('Something went wrong');
    expect(view.message).not.toContain('stack trace');
    expect(view.stale).toBe(false);
  });
});

describe('answer wording', () => {
  it('has a plain sentence for every error code and a safe default', () => {
    for (const code of ['EMBEDDING_NOT_CONFIGURED', 'MODEL_NOT_CONFIGURED', 'EMBEDDING_UNAVAILABLE', 'MODEL_UNAVAILABLE', 'MODEL_RESPONSE_INVALID', 'ANSWER_TIMED_OUT', 'ANSWER_FAILED', null]) {
      expect(errorText(code).length).toBeGreaterThan(20);
      expect(errorText(code)).not.toMatch(/[A-Z]+_[A-Z]+/);
    }
    expect(errorText('SOMETHING_NEW')).toBe(errorText(null));
  });

  it('notes only answers that are not fully grounded', () => {
    expect(statusNote('GROUNDED')).toBeNull();
    expect(statusNote(null)).toBeNull();
    expect(statusNote('PARTIAL')).toContain('part');
    expect(statusNote('INSUFFICIENT_EVIDENCE')).toContain('No supporting passage');
  });
});

describe('sources', () => {
  it('names the document while the reader may read it', () => {
    expect(sourceName(source())).toBe('Handbook.pdf');
  });

  it('uses the fixed sentence when access is gone or the name is missing', () => {
    expect(sourceName(source({ accessible: false, documentName: null }))).toBe(SOURCE_GONE);
    expect(sourceName(source({ accessible: false, documentName: 'Leaked.pdf' }))).toBe(SOURCE_GONE);
    expect(sourceName(source({ documentName: null }))).toBe(SOURCE_GONE);
  });

  it('adds page and section when there are some', () => {
    expect(sourceWhere(source())).toBe('');
    expect(sourceWhere(source({ pageNumber: 4 }))).toBe(', page 4');
    expect(sourceWhere(source({ pageNumber: 4, section: 'Leave' }))).toBe(', page 4, Leave');
    expect(sourceWhere(source({ section: 'Leave' }))).toBe(', Leave');
  });
});

describe('fieldMessage', () => {
  it('finds the message of a field', () => {
    const p = new ApiProblem(400, 'VALIDATION_FAILED', '', null, [{ field: 'question', message: 'Too long.' }]);
    expect(fieldMessage(p, 'question')).toBe('Too long.');
    expect(fieldMessage(p, 'title')).toBeNull();
    expect(fieldMessage(null, 'question')).toBeNull();
  });
});
