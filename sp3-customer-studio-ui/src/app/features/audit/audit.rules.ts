import { Bound, RetentionBody } from './audit.models';

export const MAX_PERIOD_DAYS = 92;

export interface PeriodResult {
  from?: string;
  to?: string;
  error: string | null;
}

/** Turns the two "datetime-local" values (the person's time zone) into ISO instants. Empty stays empty (server: last 7 days). */
export function toPeriod(fromLocal: string, toLocal: string): PeriodResult {
  const from = parse(fromLocal);
  const to = parse(toLocal);
  if (from === 'invalid' || to === 'invalid') return { error: 'Enter a valid date and time.' };
  if (from && to) {
    if (from.getTime() >= to.getTime()) return { error: 'The start must be before the end.' };
    if (to.getTime() - from.getTime() > MAX_PERIOD_DAYS * 86_400_000) return { error: `The period can be at most ${MAX_PERIOD_DAYS} days.` };
  }
  return { from: from?.toISOString(), to: to?.toISOString(), error: null };
}

function parse(value: string): Date | 'invalid' | null {
  if (!value.trim()) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? 'invalid' : d;
}

export interface RetentionInputs {
  conversationDays: string;
  usageRecordDays: string;
}

export interface RetentionParse {
  body: RetentionBody | null;
  errors: Partial<Record<keyof RetentionInputs, string>>;
}

/** Empty means "keep, never delete". Otherwise whole days inside the platform bounds (which may be empty). */
export function parseRetention(i: RetentionInputs, conversation: Bound, usageRecord: Bound): RetentionParse {
  const errors: RetentionParse['errors'] = {};
  const c = parseOne(i.conversationDays, conversation, 'conversationDays', errors);
  const u = parseOne(i.usageRecordDays, usageRecord, 'usageRecordDays', errors);
  if (Object.keys(errors).length > 0) return { body: null, errors };
  return { body: { conversationDays: c, usageRecordDays: u }, errors };
}

function parseOne(text: string, bound: Bound, key: keyof RetentionInputs, errors: RetentionParse['errors']): number | null {
  const t = text.trim();
  if (t === '') return null;
  if (!/^\d{1,5}$/.test(t) || Number(t) < 1) {
    errors[key] = 'Enter whole days (1 or more), or leave empty to keep everything.';
    return null;
  }
  const n = Number(t);
  if (bound.minDays !== null && n < bound.minDays) errors[key] = `The platform requires at least ${bound.minDays} days.`;
  else if (bound.maxDays !== null && n > bound.maxDays) errors[key] = `The platform allows at most ${bound.maxDays} days.`;
  return n;
}

export function describeBound(b: Bound): string {
  if (b.minDays === null && b.maxDays === null) return 'no limit set by the platform';
  if (b.minDays !== null && b.maxDays !== null) return `${b.minDays} to ${b.maxDays} days`;
  return b.minDays !== null ? `at least ${b.minDays} days` : `at most ${b.maxDays} days`;
}

export function describeDays(days: number | null): string {
  return days === null ? 'Kept, never deleted automatically' : `${days} days`;
}

export function detailLines(details: Record<string, unknown>): string[] {
  return Object.entries(details).map(([k, v]) => `${k}: ${typeof v === 'object' && v !== null ? JSON.stringify(v) : String(v)}`);
}
