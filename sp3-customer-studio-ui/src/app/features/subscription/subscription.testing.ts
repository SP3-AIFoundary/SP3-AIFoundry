import { LimitMeter, MyUsage, SubscriptionView, UsageBreakdown, UsageSummary, UsageTotals } from './subscription.models';

export function makeMeter(o: Partial<LimitMeter> = {}): LimitMeter {
  return { key: 'max_users', label: 'Users', limit: 10, overridden: false, used: 2, percent: 20, level: 'OK', ...o };
}

export function makeView(o: Partial<SubscriptionView> = {}): SubscriptionView {
  return {
    plan: { code: 'DEFAULT', name: 'Default' },
    status: 'ACTIVE',
    fallback: false,
    startAt: '2026-12-01T10:00:00Z',
    endAt: null,
    overagePolicy: 'BLOCK',
    period: { from: '2026-12-01', toExclusive: '2027-01-01' },
    limits: [makeMeter()],
    note: null,
    ...o,
  };
}

export function makeTotals(o: Partial<UsageTotals> = {}): UsageTotals {
  return {
    requests: 4,
    failures: 1,
    rejections: 0,
    inputTokens: 480,
    outputTokens: 120,
    unreportedRequests: 0,
    unknownCostRequests: 0,
    estimatedCost: [{ currency: 'USD', amount: 0.00072 }],
    ...o,
  };
}

export function makeSummary(o: Partial<UsageSummary> = {}): UsageSummary {
  return { from: '2026-12-01', to: '2026-12-30', totals: makeTotals(), note: null, ...o };
}

export function makeBreakdown(o: Partial<UsageBreakdown> = {}): UsageBreakdown {
  return { by: 'day', from: '2026-12-01', to: '2026-12-30', rows: [{ key: '2026-12-29', label: null, totals: makeTotals() }], note: null, ...o };
}

export function makeMine(o: Partial<MyUsage> = {}): MyUsage {
  return { from: '2026-12-01', to: '2026-12-30', totals: makeTotals({ requests: 2 }), ...o };
}
