import { ApiProblem } from '../../core/api/api-problem';
import { accessProblemView, fieldMessage, scoreText } from './access.text';

const problem = (status: number, code: string, details: { field: string; message: string }[] = []) => new ApiProblem(status, code, 'server text', 't-1', details);

describe('accessProblemView', () => {
  it('marks version conflicts as stale so the page offers a reload', () => {
    expect(accessProblemView(problem(409, 'DOCUMENT_VERSION_CONFLICT')).stale).toBe(true);
    expect(accessProblemView(problem(409, 'DEPARTMENT_VERSION_CONFLICT')).stale).toBe(true);
    expect(accessProblemView(problem(409, 'DEPARTMENT_NAME_CONFLICT')).stale).toBe(false);
  });

  it('explains a department that is still in use in plain words', () => {
    const v = accessProblemView(problem(409, 'DEPARTMENT_IN_USE'));
    expect(v.heading).toBe('Department still in use');
    expect(v.message).toContain('restricted');
  });

  it.each([
    ['EMBEDDING_MODEL_REQUIRED', 'No embedding model chosen'],
    ['EMBEDDING_MODELS_DIFFER', 'Different embedding models'],
    ['EMBEDDING_NOT_CONFIGURED', 'Embedding model not usable'],
    ['EMBEDDING_UNAVAILABLE', 'Embedding service unavailable'],
    ['KB_ARCHIVED', 'Knowledge base archived'],
  ])('words %s', (code, heading) => {
    expect(accessProblemView(problem(409, code)).heading).toBe(heading);
  });

  it('falls back to the general wording for other problems and never shows server text for faults', () => {
    const v = accessProblemView(problem(500, 'INTERNAL'));
    expect(v.heading).toBe('Something went wrong');
    expect(v.message).not.toContain('server text');
  });
});

describe('fieldMessage and scoreText', () => {
  it('finds the message of a field', () => {
    const p = problem(400, 'VALIDATION_FAILED', [{ field: 'name', message: 'Too long.' }]);
    expect(fieldMessage(p, 'name')).toBe('Too long.');
    expect(fieldMessage(p, 'other')).toBeNull();
    expect(fieldMessage(null, 'name')).toBeNull();
  });

  it('shows a similarity score as a whole percentage within 0..100', () => {
    expect(scoreText(0.914)).toBe('91%');
    expect(scoreText(1.4)).toBe('100%');
    expect(scoreText(-0.2)).toBe('0%');
    expect(scoreText(null)).toBe('');
  });
});
