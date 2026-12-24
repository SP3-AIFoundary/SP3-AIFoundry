import { ApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { AccessMode } from './access.models';

export const MODE_LABEL: Record<AccessMode, string> = { TENANT: 'Everyone in the organisation', RESTRICTED: 'Only the people and departments listed' };

export const MAX_PRINCIPALS = 100;
export const MAX_DEPARTMENT_MEMBERS = 1000;

const STALE_CODES = ['DOCUMENT_VERSION_CONFLICT', 'DEPARTMENT_VERSION_CONFLICT'];

/** Wording for the EPIC-07 codes. `stale` means: reload to see the current state. */
export function accessProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  const stale = STALE_CODES.includes(problem.code);
  switch (problem.code) {
    case 'DOCUMENT_VERSION_CONFLICT':
      return { kind: 'error', heading: 'Changed by someone else', message: 'This document was changed by someone else. Reload to see the latest, then try again.', stale };
    case 'DEPARTMENT_VERSION_CONFLICT':
      return { kind: 'error', heading: 'Changed by someone else', message: 'This department was changed by someone else. Reload to see the latest, then try again.', stale };
    case 'DEPARTMENT_NAME_CONFLICT':
      return { kind: 'error', heading: 'Name already used', message: 'A department with this name already exists.', stale };
    case 'DEPARTMENT_IN_USE':
      return {
        kind: 'error',
        heading: 'Department still in use',
        message: 'This department is listed on documents that are restricted. Open those documents to the whole organisation or remove the department from their lists first.',
        stale,
      };
    case 'DEPARTMENT_NOT_FOUND':
      return { kind: 'error', heading: 'Department not found', message: 'This department does not exist any more.', stale };
    case 'TENANT_NOT_ACTIVE':
      return { kind: 'error', heading: 'Account not active', message: 'This can only be changed while your organisation\u2019s account is active.', stale };
    case 'KB_NOT_FOUND':
      return { kind: 'error', heading: 'Knowledge base not found', message: 'One of the chosen knowledge bases does not exist any more.', stale };
    case 'KB_ARCHIVED':
      return { kind: 'error', heading: 'Knowledge base archived', message: 'An archived knowledge base cannot be searched. Restore it or choose another.', stale };
    case 'EMBEDDING_MODEL_REQUIRED':
      return { kind: 'error', heading: 'No embedding model chosen', message: 'Choose an embedding model for the knowledge base and let its documents be indexed first.', stale };
    case 'EMBEDDING_MODELS_DIFFER':
      return { kind: 'error', heading: 'Different embedding models', message: 'The chosen knowledge bases use different embedding models. Search them one at a time or choose the same model.', stale };
    case 'EMBEDDING_NOT_CONFIGURED':
    case 'EMBEDDING_DIMENSION_MISMATCH':
      return { kind: 'error', heading: 'Embedding model not usable', message: 'The embedding model of this knowledge base cannot be used right now. Ask your administrator to check the model and its credentials.', stale };
    case 'EMBEDDING_UNAVAILABLE':
      return { kind: 'error', heading: 'Embedding service unavailable', message: 'The embedding service did not answer. Try again in a moment.', stale };
    default:
      return { ...describeProblem(problem), stale };
  }
}

/** First server message for a field, if the API reported one. */
export function fieldMessage(problem: ApiProblem | null, field: string): string | null {
  return problem?.details.find((d) => d.field === field)?.message ?? null;
}

/** Score as a percentage with no decimals; scores are cosine similarity (0..1). */
export function scoreText(score: number | null): string {
  return score === null ? '' : `${Math.round(Math.max(0, Math.min(1, score)) * 100)}%`;
}
