import { LimitMeter, MeterLevel, SubscriptionView, UsageTotals } from './subscription.models';

export const STATUS_LABEL: Record<SubscriptionView['status'], string> = { TRIAL: 'Trial', ACTIVE: 'Active', SUSPENDED: 'Suspended' };

export const LEVEL_LABEL: Record<MeterLevel, string> = {
  NONE: 'No limit',
  OK: 'Within the limit',
  WARNING: 'Nearly used up',
  REACHED: 'Limit reached',
};

export const BREAKDOWN_LABEL: Record<string, string> = {
  day: 'Day',
  user: 'Person',
  assistant: 'Assistant',
  model: 'Model',
  kind: 'Kind of request',
};

export const KIND_LABEL: Record<string, string> = {
  CHAT: 'Chat',
  EMBEDDING_INDEX: 'Indexing',
  EMBEDDING_QUERY: 'Question embedding',
  TEST: 'Connection test',
};

export function formatNumber(n: number): string {
  return new Intl.NumberFormat('en-US').format(n);
}

export function formatBytes(bytes: number): string {
  const units = ['bytes', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let i = 0;
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024;
    i++;
  }
  return i === 0 ? `${formatNumber(bytes)} bytes` : `${Math.round(value * 10) / 10} ${units[i]}`;
}

/** A meter's number in words: storage in bytes units, the rest as counts. */
export function meterValue(m: LimitMeter, n: number): string {
  return m.key === 'max_storage_bytes' ? formatBytes(n) : formatNumber(n);
}

export function meterLimitText(m: LimitMeter): string {
  if (m.limit === null) return 'No limit';
  const unit = m.key === 'requests_per_minute_per_user' ? ' a minute for each person' : '';
  return meterValue(m, m.limit) + unit;
}

/** Meters at or past the warning level, worst first; the basis of the banner. */
export function pressing(view: SubscriptionView | null): LimitMeter[] {
  if (!view) return [];
  const rank = (m: LimitMeter) => (m.level === 'REACHED' ? 0 : 1);
  return view.limits.filter((m) => m.level === 'WARNING' || m.level === 'REACHED').sort((a, b) => rank(a) - rank(b));
}

export function costText(t: UsageTotals): string {
  if (t.estimatedCost.length === 0) return t.requests > 0 && t.unknownCostRequests > 0 ? 'Unknown' : '-';
  return t.estimatedCost.map((m) => `${m.amount} ${m.currency}`).join(', ');
}
