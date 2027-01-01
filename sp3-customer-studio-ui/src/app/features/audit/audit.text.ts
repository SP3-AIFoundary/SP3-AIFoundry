import { ActorKind, AuditOutcome } from './audit.models';

export const OUTCOME_LABEL: Record<AuditOutcome, string> = { SUCCESS: 'Succeeded', FAILURE: 'Failed', DENIED: 'Refused' };

export const ACTOR_LABEL: Record<ActorKind, string> = {
  USER: 'Person',
  PLATFORM_OPERATOR: 'SP3 platform operator',
  SYSTEM: 'System or not signed in',
};

const CODE_HINT: Record<string, string> = {
  LEGAL_HOLD_ALREADY_ACTIVE: 'A legal hold is already active.',
  LEGAL_HOLD_NOT_ACTIVE: 'No legal hold is active.',
  GOVERNANCE_VERSION_CONFLICT: 'Someone else changed this. Reload and try again.',
  IF_MATCH_REQUIRED: 'The current version is needed. Reload and try again.',
  LEGAL_HOLD_ACTIVE: 'A legal hold is active, so nothing can be permanently deleted until it is lifted.',
  DOCUMENT_NOT_ARCHIVED: 'Only an archived document can be deleted permanently. Archive it first.',
  DOCUMENT_VERSION_CONFLICT: 'The document changed in the meantime. Reload and try again.',
};

export function governanceCodeHint(code: string): string | null {
  return CODE_HINT[code] ?? null;
}
