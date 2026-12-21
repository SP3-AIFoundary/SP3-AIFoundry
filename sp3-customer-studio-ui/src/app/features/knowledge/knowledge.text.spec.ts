import { FormControl } from '@angular/forms';
import { ApiProblem } from '../../core/api/api-problem';
import { kbProblemView, noControlCharacters, notBlank } from './knowledge.text';

describe('knowledge validators', () => {
  it('notBlank refuses text that is only spaces but accepts empty (required handles that)', () => {
    expect(notBlank(new FormControl('   '))).toEqual({ blank: true });
    expect(notBlank(new FormControl(''))).toBeNull();
    expect(notBlank(new FormControl(' a '))).toBeNull();
  });

  it('noControlCharacters refuses tabs, line breaks and other control characters', () => {
    for (const bad of ['a\tb', 'a\nb', 'a\u0000b', 'a\u007fb']) {
      expect(noControlCharacters(new FormControl(bad))).toEqual({ control: true });
    }
    expect(noControlCharacters(new FormControl('Caf\u00e9 \uD83D\uDE00'))).toBeNull();
  });
});

describe('kbProblemView', () => {
  const problem = (status: number, code: string) => new ApiProblem(status, code, 'server text', null, []);

  it('marks the conflicts that need a reload as stale, with their own wording', () => {
    for (const code of ['KB_VERSION_CONFLICT', 'KB_ARCHIVED', 'KB_ALREADY_ARCHIVED', 'KB_NOT_ARCHIVED']) {
      const v = kbProblemView(problem(409, code));
      expect(v.stale).toBe(true);
      expect(v.message).not.toBe('server text');
    }
  });

  it('explains an inactive tenant without offering a reload', () => {
    const v = kbProblemView(problem(409, 'TENANT_NOT_ACTIVE'));
    expect(v.stale).toBe(false);
    expect(v.message).toContain('account is active');
  });

  it('falls back to the general wording for everything else', () => {
    expect(kbProblemView(problem(500, 'INTERNAL_ERROR')).heading).toBe('Something went wrong');
    expect(kbProblemView(problem(403, 'FORBIDDEN')).kind).toBe('denied');
  });
});
