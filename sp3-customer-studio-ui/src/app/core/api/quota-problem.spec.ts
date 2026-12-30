import { ApiProblem } from './api-problem';
import { quotaProblemView } from './quota-problem';

const problem = (code: string, details: { field: string; message: string }[] = []) => new ApiProblem(409, code, 'server text', 't-1', details);

describe('quotaProblemView', () => {
  it('names the allowance that is used up', () => {
    const v = quotaProblemView(problem('QUOTA_EXCEEDED', [{ field: 'limit', message: 'monthly_embedding_tokens' }]));
    expect(v?.heading).toBe('Monthly allowance used up');
    expect(v?.message).toContain('indexing and search allowance');
  });

  it('still helps when the limit name is unknown', () => {
    expect(quotaProblemView(problem('QUOTA_EXCEEDED'))?.message).toContain('A monthly allowance');
  });

  it.each([
    ['RATE_LIMIT_EXCEEDED', 'Too many requests'],
    ['SUBSCRIPTION_SUSPENDED', 'Subscription suspended'],
    ['USER_LIMIT_REACHED', 'User limit reached'],
    ['KB_LIMIT_REACHED', 'Limit reached'],
    ['DOCUMENT_QUOTA_EXCEEDED', 'Limit reached'],
    ['ASSISTANT_LIMIT_REACHED', 'Limit reached'],
  ])('%s has its own wording', (code, heading) => {
    expect(quotaProblemView(problem(code))?.heading).toBe(heading);
  });

  it('is silent about other codes and never shows the server text', () => {
    expect(quotaProblemView(problem('SOMETHING_ELSE'))).toBeNull();
    expect(quotaProblemView(problem('RATE_LIMIT_EXCEEDED'))?.message).not.toContain('server text');
  });
});
