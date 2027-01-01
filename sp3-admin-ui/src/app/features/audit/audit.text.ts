import { ActorKind, AuditOutcome } from './audit.models';

export const OUTCOME_LABEL: Record<AuditOutcome, string> = {
  SUCCESS: 'Succeeded',
  FAILURE: 'Failed',
  DENIED: 'Refused',
};

export const ACTOR_LABEL: Record<ActorKind, string> = {
  USER: 'Person',
  PLATFORM_OPERATOR: 'Platform operator',
  SYSTEM: 'System or not signed in',
};

/** Wording for the governance conflict and validation codes. */
const CODE_HINT: Record<string, string> = {
  LEGAL_HOLD_ALREADY_ACTIVE: 'A legal hold is already active for this tenant.',
  LEGAL_HOLD_NOT_ACTIVE: 'No legal hold is active for this tenant.',
  GOVERNANCE_VERSION_CONFLICT: 'Someone else changed this. Reload and try again.',
  IF_MATCH_REQUIRED: 'The current version is needed. Reload and try again.',
  TENANT_NOT_FOUND: 'The tenant was not found.',
};

export function governanceCodeHint(code: string): string | null {
  return CODE_HINT[code] ?? null;
}
