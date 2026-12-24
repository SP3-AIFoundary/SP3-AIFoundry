import { ApiProblem } from '../../core/api/api-problem';
import { makeDetail, makeVersion } from './assistant.testing';
import { ASSISTANT_LIMITS, AssistantForm, assistantProblemView, checkForm, formFrom, sameForm, toBody } from './assistant.text';

const problem = (status: number, code: string) => new ApiProblem(status, code, 'server text', 't-1', []);

function form(overrides: Partial<AssistantForm> = {}): AssistantForm {
  return { ...formFrom(makeDetail()), ...overrides };
}

describe('assistantProblemView', () => {
  it('marks version conflicts as stale so the page offers a reload', () => {
    expect(assistantProblemView(problem(409, 'ASSISTANT_VERSION_CONFLICT')).stale).toBe(true);
    expect(assistantProblemView(problem(409, 'ASSISTANT_NAME_CONFLICT')).stale).toBe(false);
  });

  it.each([
    ['ASSISTANT_NAME_CONFLICT', 'Name already used'],
    ['ASSISTANT_LIMIT_REACHED', 'Limit reached'],
    ['ASSISTANT_NOT_READY', 'Not ready to publish'],
    ['ASSISTANT_NO_DRAFT', 'No draft'],
    ['ASSISTANT_ARCHIVED', 'Assistant archived'],
    ['EMBEDDING_MODELS_DIFFER', 'Different embedding models'],
  ])('words %s', (code, heading) => {
    expect(assistantProblemView(problem(409, code)).heading).toBe(heading);
  });

  it('never shows server text for faults', () => {
    const v = assistantProblemView(problem(500, 'INTERNAL'));
    expect(v.heading).toBe('Something went wrong');
    expect(v.message).not.toContain('server text');
  });
});

describe('formFrom', () => {
  it('starts from the live version when there is no draft', () => {
    const f = formFrom(makeDetail());
    expect(f.name).toBe('HR helper');
    expect(f.instructions).toBe('Answer politely.');
    expect(f.modelId).toBe('m-1');
    expect(f.temperature).toBe('0.5');
    expect(f.retrievalLimit).toBe('8');
    expect(f.knowledgeBaseIds).toEqual(['kb-1']);
  });

  it('prefers the draft', () => {
    const d = makeDetail({ draft: makeVersion({ state: 'DRAFT', versionNumber: 2, instructions: 'New text' }) });
    expect(formFrom(d).instructions).toBe('New text');
  });

  it('gives a new assistant the defaults', () => {
    const f = formFrom(makeDetail({ published: null }));
    expect(f.instructions).toBe('');
    expect(f.modelId).toBe('');
    expect(f.retrievalLimit).toBe(String(ASSISTANT_LIMITS.retrievalDefault));
    expect(f.knowledgeBaseIds).toEqual([]);
  });
});

describe('sameForm', () => {
  it('compares every field including the order of knowledge bases', () => {
    expect(sameForm(form(), form())).toBe(true);
    expect(sameForm(form(), form({ instructions: 'x' }))).toBe(false);
    expect(sameForm(form({ knowledgeBaseIds: ['a', 'b'] }), form({ knowledgeBaseIds: ['b', 'a'] }))).toBe(false);
  });
});

describe('checkForm', () => {
  it('accepts the form of a normal assistant', () => {
    expect(checkForm(form())).toEqual({});
  });

  it('checks the name', () => {
    expect(checkForm(form({ name: '   ' })).name).toBeDefined();
    expect(checkForm(form({ name: 'x'.repeat(101) })).name).toBeDefined();
    expect(checkForm(form({ name: 'x'.repeat(100) })).name).toBeUndefined();
  });

  it('checks text lengths', () => {
    expect(checkForm(form({ description: 'x'.repeat(501) })).description).toBeDefined();
    expect(checkForm(form({ instructions: 'x'.repeat(4001) })).instructions).toBeDefined();
    expect(checkForm(form({ abstainMessage: 'x'.repeat(501) })).abstainMessage).toBeDefined();
  });

  it.each([
    ['temperature', '1.5'],
    ['temperature', '-0.1'],
    ['temperature', '0.123'],
    ['temperature', 'warm'],
    ['minSimilarity', '1.1'],
    ['minSimilarity', '0.1234'],
    ['retrievalLimit', '0'],
    ['retrievalLimit', '21'],
    ['retrievalLimit', '2.5'],
    ['retrievalLimit', ''],
    ['maxOutputTokens', '0'],
    ['maxOutputTokens', '100001'],
    ['maxOutputTokens', '1.5'],
  ] as const)('rejects %s = "%s"', (field, value) => {
    expect(checkForm(form({ [field]: value }))[field]).toBeDefined();
  });

  it.each([
    ['temperature', ''],
    ['temperature', '0'],
    ['temperature', '1'],
    ['temperature', '0,7'],
    ['minSimilarity', '0.35'],
    ['retrievalLimit', '20'],
    ['maxOutputTokens', '100000'],
  ] as const)('accepts %s = "%s"', (field, value) => {
    expect(checkForm(form({ [field]: value }))[field]).toBeUndefined();
  });

  it('allows at most ten knowledge bases', () => {
    const ids = Array.from({ length: 11 }, (_, i) => `kb-${i}`);
    expect(checkForm(form({ knowledgeBaseIds: ids })).knowledgeBaseIds).toBeDefined();
    expect(checkForm(form({ knowledgeBaseIds: ids.slice(0, 10) })).knowledgeBaseIds).toBeUndefined();
  });
});

describe('toBody', () => {
  it('turns empty optional fields into null and numbers into numbers', () => {
    const body = toBody(
      form({ name: '  Name ', description: '  ', modelId: '', temperature: '0,7', maxOutputTokens: '', minSimilarity: '0.25', retrievalLimit: '12', abstainMessage: '' }),
    );
    expect(body).toEqual({
      name: 'Name',
      description: null,
      instructions: 'Answer politely.',
      modelId: null,
      maxOutputTokens: null,
      temperature: 0.7,
      retrievalLimit: 12,
      minSimilarity: 0.25,
      abstainMessage: null,
      knowledgeBaseIds: ['kb-1'],
    });
  });
});
