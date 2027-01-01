import { Bound, Bounds } from './audit.models';

export const MAX_PERIOD_DAYS = 92;
export const MAX_DAYS = 36500;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isUuid(value: string): boolean {
  return UUID.test(value.trim());
}

export interface PeriodResult {
  from?: string;
  to?: string;
  error: string | null;
}

/**
 * Turns the two "datetime-local" values (the person's own time zone) into ISO instants for the API. Empty fields stay empty (the server
 * then uses the last 7 days). The server enforces the same limits; this only gives the answer before the round trip.
 */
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

export interface BoundInputs {
  conversationMin: string;
  conversationMax: string;
  usageMin: string;
  usageMax: string;
}

export function boundsToInputs(b: Bounds): BoundInputs {
  const s = (n: number | null) => (n === null ? '' : String(n));
  return { conversationMin: s(b.conversation.minDays), conversationMax: s(b.conversation.maxDays), usageMin: s(b.usageRecord.minDays), usageMax: s(b.usageRecord.maxDays) };
}

export interface BoundsParse {
  bounds: Bounds | null;
  errors: Partial<Record<keyof BoundInputs, string>>;
}

/** Empty means "no bound". Whole days from 1 to 36500; the minimum must not be above the maximum. */
export function parseBounds(i: BoundInputs): BoundsParse {
  const errors: BoundsParse['errors'] = {};
  const conv = parsePair(i.conversationMin, i.conversationMax, 'conversationMin', 'conversationMax', errors);
  const usage = parsePair(i.usageMin, i.usageMax, 'usageMin', 'usageMax', errors);
  if (Object.keys(errors).length > 0) return { bounds: null, errors };
  return { bounds: { conversation: conv, usageRecord: usage }, errors };
}

function parsePair(min: string, max: string, minKey: keyof BoundInputs, maxKey: keyof BoundInputs, errors: BoundsParse['errors']): Bound {
  const lo = parseDays(min, minKey, errors);
  const hi = parseDays(max, maxKey, errors);
  if (lo !== null && hi !== null && lo > hi) errors[minKey] = 'The minimum cannot be more than the maximum.';
  return { minDays: lo, maxDays: hi };
}

function parseDays(text: string, key: keyof BoundInputs, errors: BoundsParse['errors']): number | null {
  const t = text.trim();
  if (t === '') return null;
  if (!/^\d{1,5}$/.test(t) || Number(t) < 1 || Number(t) > MAX_DAYS) {
    errors[key] = `Enter whole days from 1 to ${MAX_DAYS}, or leave empty.`;
    return null;
  }
  return Number(t);
}

export function describeBound(b: Bound): string {
  if (b.minDays === null && b.maxDays === null) return 'No bound';
  if (b.minDays !== null && b.maxDays !== null) return `${b.minDays} to ${b.maxDays} days`;
  return b.minDays !== null ? `at least ${b.minDays} days` : `at most ${b.maxDays} days`;
}

export function describeDays(days: number | null): string {
  return days === null ? 'Kept (no deletion)' : `${days} days`;
}

/** Details as short "key: value" lines for the table. Nested values are shown as compact JSON. */
export function detailLines(details: Record<string, unknown>): string[] {
  return Object.entries(details).map(([k, v]) => `${k}: ${typeof v === 'object' && v !== null ? JSON.stringify(v) : String(v)}`);
}
