import { ApiProblem } from './api-problem';
import { ProblemView } from './problem-view';

/** What each limit name from the API means in plain words. */
const LIMIT_TEXT: Record<string, string> = {
  monthly_input_tokens: 'chat input allowance',
  monthly_output_tokens: 'chat answer allowance',
  monthly_embedding_tokens: 'indexing and search allowance',
  max_users: 'number of people',
  max_knowledge_bases: 'number of knowledge bases',
  max_assistants: 'number of assistants',
  max_documents: 'number of documents',
  max_storage_bytes: 'storage',
};

/**
 * Wording for the plan and usage limit codes (EPIC-10). Returns null for any other code so the caller can carry on with its own
 * wording. The server's message is not shown for these: it is correct but written for developers as well.
 */
export function quotaProblemView(problem: ApiProblem): ProblemView | null {
  const e = (heading: string, message: string): ProblemView => ({ kind: 'error', heading, message });
  switch (problem.code) {
    case 'QUOTA_EXCEEDED': {
      const limit = problem.details.find((d) => d.field === 'limit')?.message ?? '';
      const what = LIMIT_TEXT[limit];
      return e(
        'Monthly allowance used up',
        (what ? `The ${what} of your plan is used up for this month. ` : 'A monthly allowance of your plan is used up. ') +
          'It starts again next month, or ask your administrator about a larger plan.',
      );
    }
    case 'RATE_LIMIT_EXCEEDED':
      return e('Too many requests', 'You have asked too many questions in a short time. Wait a minute and try again.');
    case 'SUBSCRIPTION_SUSPENDED':
      return e('Subscription suspended', 'Uploads and questions are paused for your organisation. You can still read and delete. Contact your administrator.');
    case 'USER_LIMIT_REACHED':
      return e('User limit reached', 'Your plan allows no more people. Deactivate someone you no longer need, or ask about a larger plan.');
    case 'KB_LIMIT_REACHED':
      return e('Limit reached', 'Your plan allows no more knowledge bases. Archive one you no longer need, or ask your administrator.');
    case 'DOCUMENT_QUOTA_EXCEEDED':
      return e('Limit reached', 'Your plan has reached its document or storage limit. Archive documents you no longer need, or ask your administrator.');
    case 'ASSISTANT_LIMIT_REACHED':
      return e('Limit reached', 'Your plan allows no more assistants. Archive one you no longer need, or ask your administrator.');
    default:
      return null;
  }
}
