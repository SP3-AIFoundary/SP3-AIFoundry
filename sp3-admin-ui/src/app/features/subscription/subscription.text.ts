import { SubscriptionStatus } from './subscription.models';

export const SUBSCRIPTION_STATUS_LABEL: Record<SubscriptionStatus, string> = {
  TRIAL: 'Trial',
  ACTIVE: 'Active',
  SUSPENDED: 'Suspended',
};

export const SUBSCRIPTION_STATUS_HELP: Record<SubscriptionStatus, string> = {
  TRIAL: 'Works like Active. The label shows the tenant is still trying the service.',
  ACTIVE: 'Normal use within the limits.',
  SUSPENDED: 'New uploads and new model requests are blocked. Reading and deleting still work.',
};

/** Wording for the plan and subscription conflict codes, so the operator knows what to do next. */
const CODE_HINT: Record<string, string> = {
  PLAN_CODE_EXISTS: 'A plan with this code already exists.',
  DEFAULT_PLAN_PROTECTED: 'The DEFAULT plan cannot be retired.',
  PLAN_IN_USE: 'Tenants are still on this plan. Move them to another plan before retiring it.',
  PLAN_RETIRED: 'This plan is retired and cannot be given to a tenant.',
  PLAN_NOT_FOUND: 'The plan was not found.',
  SUBSCRIPTION_VERSION_CONFLICT: 'Someone else changed this. Reload and try again.',
  TENANT_CLOSED: 'The tenant is closed and cannot be changed.',
  IF_MATCH_REQUIRED: 'The current version is needed. Reload and try again.',
};

export function subscriptionCodeHint(code: string): string | null {
  return CODE_HINT[code] ?? null;
}

export const BREAKDOWN_LABEL: Record<string, string> = {
  tenant: 'Tenant',
  model: 'Model',
  day: 'Day',
  kind: 'Kind of request',
};

export const KIND_LABEL: Record<string, string> = {
  CHAT: 'Chat',
  EMBEDDING_INDEX: 'Indexing',
  EMBEDDING_QUERY: 'Question embedding',
  TEST: 'Connection test',
};
