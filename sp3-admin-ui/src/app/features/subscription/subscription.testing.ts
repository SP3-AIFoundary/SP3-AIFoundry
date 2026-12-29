import { Plan, TenantSubscription, UsageBreakdown, UsageSummary, UsageTotals } from './subscription.models';

export function makePlan(o: Partial<Plan> = {}): Plan {
  return {
    id: 'pl1',
    code: 'TEAM',
    name: 'Team',
    description: null,
    limits: { max_users: 10, max_storage_bytes: 5368709120 },
    status: 'ACTIVE',
    subscribers: 0,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    version: 2,
    ...o,
  };
}

export function makeSubscription(o: Partial<TenantSubscription> = {}): TenantSubscription {
  return {
    tenantId: 'abc',
    planId: 'pl1',
    planCode: 'TEAM',
    planName: 'Team',
    status: 'ACTIVE',
    fallback: false,
    startAt: '2026-12-01T10:00:00Z',
    endAt: null,
    planLimits: { max_users: 10 },
    limitOverrides: {},
    effectiveLimits: { max_users: 10 },
    version: 4,
    ...o,
  };
}

export function makeTotals(o: Partial<UsageTotals> = {}): UsageTotals {
  return {
    requests: 3,
    failures: 1,
    rejections: 0,
    inputTokens: 360,
    outputTokens: 90,
    unreportedRequests: 0,
    unknownCostRequests: 0,
    estimatedCost: [{ currency: 'USD', amount: 0.00054 }],
    ...o,
  };
}

export function makeUsageSummary(o: Partial<UsageSummary> = {}): UsageSummary {
  return { from: '2026-12-01', to: '2026-12-29', totals: makeTotals(), note: null, ...o };
}

export function makeBreakdown(o: Partial<UsageBreakdown> = {}): UsageBreakdown {
  return {
    by: 'tenant',
    from: '2026-12-01',
    to: '2026-12-29',
    rows: [{ key: 't1', label: 'Acme Corp', totals: makeTotals() }],
    note: null,
    ...o,
  };
}
