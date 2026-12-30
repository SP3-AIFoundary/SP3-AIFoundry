import { ApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { quotaProblemView } from '../../core/api/quota-problem';
import { AccessMode, AssistantDetail, AssistantStatus, AssistantStatusFilter, AssistantVersion, UpdateAssistantBody, VersionState } from './assistant.models';

/** Client-side mirrors of the API rules, for fast feedback only. The server is authoritative. */
export const ASSISTANT_LIMITS = {
  nameMax: 100,
  descriptionMax: 500,
  instructionsMax: 4000,
  abstainMax: 500,
  maxKnowledgeBases: 10,
  retrievalMin: 1,
  retrievalMax: 20,
  retrievalDefault: 8,
  maxOutputTokensMax: 100000,
} as const;

export const ASSISTANT_FILTERS: readonly AssistantStatusFilter[] = ['OPEN', 'DRAFT', 'PUBLISHED', 'ARCHIVED', 'ALL'];

export const FILTER_LABEL: Record<AssistantStatusFilter, string> = {
  OPEN: 'Draft and published',
  DRAFT: 'Draft only',
  PUBLISHED: 'Published',
  ARCHIVED: 'Archived',
  ALL: 'All',
};

export const STATUS_LABEL: Record<AssistantStatus, string> = { DRAFT: 'Draft', PUBLISHED: 'Published', ARCHIVED: 'Archived' };
export const STATE_LABEL: Record<VersionState, string> = { DRAFT: 'Draft', PUBLISHED: 'Live', SUPERSEDED: 'Replaced' };
export const ACCESS_LABEL: Record<AccessMode, string> = {
  ALL: 'Everyone who may use assistants',
  RESTRICTED: 'Only the roles and departments listed',
};

const STALE_CODES = ['ASSISTANT_VERSION_CONFLICT'];

/** Wording for the EPIC-08 codes. `stale` means: reload to see the current state. */
export function assistantProblemView(problem: ApiProblem): ProblemView & { stale: boolean } {
  const stale = STALE_CODES.includes(problem.code);
  const e = (heading: string, message: string): ProblemView & { stale: boolean } => ({ kind: 'error', heading, message, stale });
  switch (problem.code) {
    case 'ASSISTANT_VERSION_CONFLICT':
      return e('Changed by someone else', 'This assistant was changed by someone else. Reload to see the latest, then try again.');
    case 'ASSISTANT_NAME_CONFLICT':
      return e('Name already used', 'An assistant with this name already exists. Names are not case-sensitive, and archived assistants keep their names.');
    case 'ASSISTANT_LIMIT_REACHED':
      return e('Limit reached', 'Your plan allows no more assistants. Archive one you no longer need, or ask your administrator.');
    case 'ASSISTANT_NOT_FOUND':
      return e('Assistant not found', 'This assistant does not exist any more.');
    case 'ASSISTANT_VERSION_NOT_FOUND':
      return e('Version not found', 'This version does not exist.');
    case 'ASSISTANT_NOT_READY':
      return e('Not ready to publish', 'Some things still have to be fixed before this assistant can go live. They are listed below.');
    case 'ASSISTANT_NO_DRAFT':
      return e('No draft', 'There is no draft to publish or to try. Edit the assistant first.');
    case 'ASSISTANT_NOT_PUBLISHED':
      return e('Not published yet', 'This assistant has no live version yet.');
    case 'ASSISTANT_HAS_NO_KNOWLEDGE_BASES':
      return e('No knowledge bases', 'Choose at least one knowledge base for this version first.');
    case 'ASSISTANT_ARCHIVED':
      return e('Assistant archived', 'An archived assistant cannot be changed. Restore it first.');
    case 'ASSISTANT_ALREADY_ARCHIVED':
      return e('Already archived', 'This assistant is already archived.');
    case 'ASSISTANT_NOT_ARCHIVED':
      return e('Not archived', 'This assistant is not archived.');
    case 'ASSISTANT_VERSION_IS_DRAFT':
      return e('Already the draft', 'This version is already the draft.');
    case 'TENANT_NOT_ACTIVE':
      return e('Account not active', 'This can only be changed while your organisation\u2019s account is active.');
    case 'TENANT_CLOSED':
      return e('Account closed', 'Your organisation\u2019s account is closed.');
    case 'DEPARTMENT_NOT_FOUND':
      return e('Department not found', 'One of the chosen departments does not exist any more.');
    case 'KB_NOT_FOUND':
      return e('Knowledge base not found', 'One of the chosen knowledge bases does not exist any more.');
    case 'EMBEDDING_MODEL_REQUIRED':
      return e('No embedding model chosen', 'A chosen knowledge base has no embedding model yet.');
    case 'EMBEDDING_MODELS_DIFFER':
      return e('Different embedding models', 'The chosen knowledge bases use different embedding models and cannot be searched together.');
    case 'EMBEDDING_NOT_CONFIGURED':
    case 'EMBEDDING_DIMENSION_MISMATCH':
      return e('Embedding model not usable', 'The embedding model of a chosen knowledge base cannot be used right now. Ask your administrator to check the model and its credentials.');
    case 'EMBEDDING_UNAVAILABLE':
      return e('Embedding service unavailable', 'The embedding service did not answer. Try again in a moment.');
    default:
      return { ...(quotaProblemView(problem) ?? describeProblem(problem)), stale };
  }
}

/** First server message for a field, if the API reported one. */
export function fieldMessage(problem: ApiProblem | null, field: string): string | null {
  return problem?.details.find((d) => d.field === field)?.message ?? null;
}

/** What the person edits. Numbers are kept as text so a half-typed value is not lost. */
export interface AssistantForm {
  name: string;
  description: string;
  instructions: string;
  modelId: string;
  maxOutputTokens: string;
  temperature: string;
  retrievalLimit: string;
  minSimilarity: string;
  abstainMessage: string;
  knowledgeBaseIds: string[];
}

const text = (n: number | null): string => (n === null ? '' : String(n));

/** The form starts from the draft; without one, from the live version; a new assistant has neither. */
export function formFrom(detail: AssistantDetail): AssistantForm {
  const v: AssistantVersion | null = detail.draft ?? detail.published;
  return {
    name: detail.summary.name,
    description: detail.summary.description ?? '',
    instructions: v?.instructions ?? '',
    modelId: v?.model?.modelId ?? '',
    maxOutputTokens: text(v?.maxOutputTokens ?? null),
    temperature: text(v?.temperature ?? null),
    retrievalLimit: String(v?.retrievalLimit ?? ASSISTANT_LIMITS.retrievalDefault),
    minSimilarity: text(v?.minSimilarity ?? null),
    abstainMessage: v?.abstainMessage ?? '',
    knowledgeBaseIds: v?.knowledgeBases.map((k) => k.knowledgeBaseId) ?? [],
  };
}

export function sameForm(a: AssistantForm, b: AssistantForm): boolean {
  return (
    a.name === b.name &&
    a.description === b.description &&
    a.instructions === b.instructions &&
    a.modelId === b.modelId &&
    a.maxOutputTokens === b.maxOutputTokens &&
    a.temperature === b.temperature &&
    a.retrievalLimit === b.retrievalLimit &&
    a.minSimilarity === b.minSimilarity &&
    a.abstainMessage === b.abstainMessage &&
    a.knowledgeBaseIds.length === b.knowledgeBaseIds.length &&
    a.knowledgeBaseIds.every((id, i) => id === b.knowledgeBaseIds[i])
  );
}

function number(raw: string): number | null {
  const t = raw.trim().replace(',', '.');
  if (t === '') return null;
  const n = Number(t);
  return Number.isFinite(n) ? n : Number.NaN;
}

export type FormErrors = Partial<Record<keyof AssistantForm, string>>;

/** Quick checks before sending. The server checks again and its messages are shown for anything missed here. */
export function checkForm(f: AssistantForm): FormErrors {
  const errors: FormErrors = {};
  const L = ASSISTANT_LIMITS;
  const name = f.name.trim();
  if (name.length < 1) errors.name = 'Enter a name.';
  else if (name.length > L.nameMax) errors.name = `Use at most ${L.nameMax} characters.`;
  if (f.description.length > L.descriptionMax) errors.description = `Use at most ${L.descriptionMax} characters.`;
  if (f.instructions.length > L.instructionsMax) errors.instructions = `Use at most ${L.instructionsMax} characters.`;
  if (f.abstainMessage.length > L.abstainMax) errors.abstainMessage = `Use at most ${L.abstainMax} characters.`;

  const tokens = number(f.maxOutputTokens);
  if (tokens !== null && (!Number.isInteger(tokens) || tokens < 1 || tokens > L.maxOutputTokensMax)) {
    errors.maxOutputTokens = `Enter a whole number from 1 to ${L.maxOutputTokensMax}, or leave empty.`;
  }
  const temperature = number(f.temperature);
  if (temperature !== null && (Number.isNaN(temperature) || temperature < 0 || temperature > 1 || decimals(f.temperature) > 2)) {
    errors.temperature = 'Enter a number from 0 to 1 with at most 2 decimals, or leave empty.';
  }
  const limit = number(f.retrievalLimit);
  if (limit === null || !Number.isInteger(limit) || limit < L.retrievalMin || limit > L.retrievalMax) {
    errors.retrievalLimit = `Enter a whole number from ${L.retrievalMin} to ${L.retrievalMax}.`;
  }
  const min = number(f.minSimilarity);
  if (min !== null && (Number.isNaN(min) || min < 0 || min > 1 || decimals(f.minSimilarity) > 3)) {
    errors.minSimilarity = 'Enter a number from 0 to 1 with at most 3 decimals, or leave empty.';
  }
  if (f.knowledgeBaseIds.length > L.maxKnowledgeBases) {
    errors.knowledgeBaseIds = `Choose at most ${L.maxKnowledgeBases} knowledge bases.`;
  }
  return errors;
}

function decimals(raw: string): number {
  const t = raw.trim().replace(',', '.');
  const i = t.indexOf('.');
  return i < 0 ? 0 : t.length - i - 1;
}

/** Call only when {@link checkForm} found no errors. */
export function toBody(f: AssistantForm): UpdateAssistantBody {
  const tokens = number(f.maxOutputTokens);
  const temperature = number(f.temperature);
  const min = number(f.minSimilarity);
  return {
    name: f.name.trim(),
    description: f.description.trim() || null,
    instructions: f.instructions,
    modelId: f.modelId || null,
    maxOutputTokens: tokens,
    temperature,
    retrievalLimit: number(f.retrievalLimit) ?? ASSISTANT_LIMITS.retrievalDefault,
    minSimilarity: min,
    abstainMessage: f.abstainMessage.trim() || null,
    knowledgeBaseIds: f.knowledgeBaseIds,
  };
}
