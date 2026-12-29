export type PlanStatus = 'ACTIVE' | 'RETIRED';
export type SubscriptionStatus = 'TRIAL' | 'ACTIVE' | 'SUSPENDED';
export type OveragePolicy = 'BLOCK' | 'ALLOW';

/** A limit object as the API sends and accepts it: whole numbers by name, plus overage_policy. */
export type Limits = Record<string, number | string>;

export interface Plan {
  id: string;
  code: string;
  name: string;
  description: string | null;
  limits: Limits;
  status: PlanStatus;
  subscribers: number;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface CreatePlanBody {
  code: string;
  name: string;
  description: string | null;
  limits: Limits;
}

export interface UpdatePlanBody {
  name?: string;
  description?: string | null;
  limits?: Limits;
  status?: PlanStatus;
}

export interface TenantSubscription {
  tenantId: string;
  planId: string;
  planCode: string;
  planName: string;
  status: SubscriptionStatus;
  /** True when the tenant has no subscription yet and is treated as being on the DEFAULT plan. */
  fallback: boolean;
  startAt: string | null;
  endAt: string | null;
  planLimits: Limits;
  limitOverrides: Limits;
  effectiveLimits: Limits;
  /** Null while fallback. Sent back as If-Match. */
  version: number | null;
}

export interface AssignBody {
  planId: string;
  status: SubscriptionStatus;
  limitOverrides: Limits;
}

export interface Money {
  currency: string;
  amount: number | string;
}

export interface UsageTotals {
  requests: number;
  failures: number;
  rejections: number;
  inputTokens: number;
  outputTokens: number;
  unreportedRequests: number;
  unknownCostRequests: number;
  estimatedCost: Money[];
}

export interface UsageSummary {
  from: string;
  to: string;
  totals: UsageTotals;
  note: string | null;
}

export interface UsageRow {
  key: string;
  label: string | null;
  totals: UsageTotals;
}

export interface UsageBreakdown {
  by: string;
  from: string;
  to: string;
  rows: UsageRow[];
  note: string | null;
}

export interface UsageQuery {
  from?: string;
  to?: string;
  tenantId?: string;
  by?: string;
}
