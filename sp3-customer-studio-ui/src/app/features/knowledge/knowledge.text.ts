import { AbstractControl, ValidationErrors } from '@angular/forms';
import { ApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { quotaProblemView } from '../../core/api/quota-problem';
import { KbStatus, KbStatusFilter } from './knowledge.models';

/** Client-side mirrors of the API rules, for fast feedback only. The server is authoritative. */
export const KB_LIMITS = { nameMax: 200, descriptionMax: 2000 } as const;

export const KB_STATUSES: readonly KbStatusFilter[] = ['ACTIVE', 'ARCHIVED', 'ALL'];

export const STATUS_LABEL: Record<KbStatus, string> = { ACTIVE: 'Active', ARCHIVED: 'Archived' };
export const FILTER_LABEL: Record<KbStatusFilter, string> = { ACTIVE: 'Active', ARCHIVED: 'Archived', ALL: 'All' };

// eslint-disable-next-line no-control-regex
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;

export function notBlank(control: AbstractControl): ValidationErrors | null {
  const value = control.value;
  return typeof value === 'string' && value.length > 0 && value.trim().length === 0 ? { blank: true } : null;
}

export function noControlCharacters(control: AbstractControl): ValidationErrors | null {
  const value = control.value;
  return typeof value === 'string' && CONTROL.test(value) ? { control: true } : null;
}

export const NAME_CONFLICT_MESSAGE =
  'A knowledge base with this name already exists. Names are not case-sensitive, and archived knowledge bases keep their names.';

/** The only vector size the platform stores; models of another size cannot be chosen. */
export const SUPPORTED_DIMENSIONS = 1024;

const STALE_CODES = ['KB_VERSION_CONFLICT', 'KB_ARCHIVED', 'KB_ALREADY_ARCHIVED', 'KB_NOT_ARCHIVED'];

/** A view of the problem with its own wording for the knowledge-base codes. `stale` means: reload to see the current state. */
export function kbProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  const stale = STALE_CODES.includes(problem.code);
  switch (problem.code) {
    case 'KB_VERSION_CONFLICT':
      return {
        kind: 'error',
        heading: 'Changed by someone else',
        message: 'This knowledge base was changed by someone else. Reload it to see the latest version, then try again.',
        stale,
      };
    case 'KB_ARCHIVED':
      return { kind: 'error', heading: 'Archived', message: 'An archived knowledge base cannot be edited. Restore it first.', stale };
    case 'KB_ALREADY_ARCHIVED':
    case 'KB_NOT_ARCHIVED':
      return {
        kind: 'error',
        heading: 'Already changed',
        message: 'Someone else has already changed the status of this knowledge base. Reload to see its current state.',
        stale,
      };
    case 'TENANT_NOT_ACTIVE':
      return {
        kind: 'error',
        heading: 'Account not active',
        message: 'Knowledge bases can only be changed while your organisation\u2019s account is active.',
        stale,
      };
    default:
      return { ...(quotaProblemView(problem) ?? describeProblem(problem)), stale };
  }
}

/** Wording for the embedding codes; everything else falls back to the knowledge-base wording. */
export function embeddingProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  switch (problem.code) {
    case 'EMBEDDING_MODEL_LOCKED':
      return {
        kind: 'error',
        heading: 'Model is locked',
        message: 'This knowledge base already has indexed documents from another model. Use \u201cRe-index\u201d to change the model; the documents are then indexed again.',
        stale: true,
      };
    case 'EMBEDDING_MODEL_REQUIRED':
      return { kind: 'error', heading: 'Choose a model', message: 'Choose an embedding model for this knowledge base first.', stale: false };
    default:
      return kbProblemView(problem);
  }
}
