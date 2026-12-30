export type MeterLevel = 'NONE' | 'OK' | 'WARNING' | 'REACHED';

export interface LimitMeter {
  key: string;
  label: string;
  /** Null = unlimited. */
  limit: number | null;
  overridden: boolean;
  /** Null for a rate limit, which has no running total. */
  used: number | null;
  percent: number | null;
  level: MeterLevel;
}

export interface SubscriptionView {
  plan: { code: string; name: string };
  status: 'TRIAL' | 'ACTIVE' | 'SUSPENDED';
  fallback: boolean;
  startAt: string | null;
  endAt: string | null;
  overagePolicy: string | null;
  period: { from: string; toExclusive: string };
  limits: LimitMeter[];
  note: string | null;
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

export interface MyUsage {
  from: string;
  to: string;
  totals: UsageTotals;
}

export interface UsageQuery {
  from?: string;
  to?: string;
  by?: string;
}
