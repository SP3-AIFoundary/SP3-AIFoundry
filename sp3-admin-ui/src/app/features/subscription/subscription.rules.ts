import { Limits } from './subscription.models';

export interface LimitDef {
  key: string;
  label: string;
  unit: string;
  hint: string;
}

/** The limits a plan can hold, in the order the screens show them. Names match the API (LimitKey on the server). */
export const LIMIT_DEFS: readonly LimitDef[] = [
  { key: 'max_users', label: 'Users', unit: 'users', hint: 'Invited and active people.' },
  { key: 'max_knowledge_bases', label: 'Knowledge bases', unit: 'knowledge bases', hint: 'Not counting archived ones.' },
  { key: 'max_assistants', label: 'Assistants', unit: 'assistants', hint: 'Not counting archived ones.' },
  { key: 'max_documents', label: 'Documents', unit: 'documents', hint: 'All stored documents.' },
  { key: 'max_storage_bytes', label: 'Storage', unit: 'bytes', hint: 'Bytes of stored files (5 GB is 5368709120).' },
  { key: 'monthly_input_tokens', label: 'Chat input tokens a month', unit: 'tokens', hint: 'Calendar month, UTC.' },
  { key: 'monthly_output_tokens', label: 'Chat output tokens a month', unit: 'tokens', hint: 'Calendar month, UTC.' },
  { key: 'monthly_embedding_tokens', label: 'Embedding tokens a month', unit: 'tokens', hint: 'Indexing and question embedding.' },
  { key: 'requests_per_minute_per_user', label: 'Requests a minute for each user', unit: 'requests', hint: 'Questions asked by one person in one minute.' },
];

export const OVERAGE_KEY = 'overage_policy';
export const MAX_LIMIT = 999_999_999_999_999;

/** What the limits editor holds: one text per limit (blank = no limit) and the overage policy ('' = leave to the plan). */
export interface LimitInputs {
  values: Record<string, string>;
  overage: '' | 'BLOCK' | 'ALLOW';
}

export function emptyInputs(): LimitInputs {
  return { values: {}, overage: '' };
}

export function limitsToInputs(limits: Limits | null | undefined): LimitInputs {
  const values: Record<string, string> = {};
  for (const def of LIMIT_DEFS) {
    const v = limits?.[def.key];
    if (typeof v === 'number') values[def.key] = String(v);
  }
  const o = limits?.[OVERAGE_KEY];
  return { values, overage: o === 'BLOCK' || o === 'ALLOW' ? o : '' };
}

export interface ParsedLimits {
  limits: Limits;
  /** Problems by limit key (or OVERAGE_KEY); empty when the input is fine. */
  errors: Record<string, string>;
}

/** Turns what the person typed into a limit object. Blank means "no limit". Only whole numbers from 0 are accepted. */
export function parseLimitInputs(input: LimitInputs): ParsedLimits {
  const limits: Limits = {};
  const errors: Record<string, string> = {};
  for (const def of LIMIT_DEFS) {
    const raw = (input.values[def.key] ?? '').trim();
    if (raw === '') continue;
    if (!/^\d{1,15}$/.test(raw)) {
      errors[def.key] = `${def.label} must be a whole number from 0 to ${MAX_LIMIT}, or left empty for no limit.`;
      continue;
    }
    limits[def.key] = Number(raw);
  }
  if (input.overage) limits[OVERAGE_KEY] = input.overage;
  return { limits, errors };
}

export function formatNumber(n: number): string {
  return new Intl.NumberFormat('en-US').format(n);
}

/** Bytes in the largest sensible binary unit, for example 5368709120 -> "5 GB". */
export function formatBytes(bytes: number): string {
  const units = ['bytes', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let i = 0;
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024;
    i++;
  }
  const rounded = Math.round(value * 10) / 10;
  return i === 0 ? `${formatNumber(bytes)} bytes` : `${rounded} ${units[i]}`;
}

/** One limit in words; "No limit" when the plan does not set it. */
export function describeLimit(key: string, limits: Limits): string {
  const v = limits[key];
  if (typeof v !== 'number') return 'No limit';
  return key === 'max_storage_bytes' ? `${formatBytes(v)} (${formatNumber(v)} bytes)` : formatNumber(v);
}

export function overageText(limits: Limits): string {
  return limits[OVERAGE_KEY] === 'ALLOW' ? 'Continue when a token allowance is used up' : 'Stop when a token allowance is used up';
}

/** Names of the limits whose number differs between two limit objects (for "overridden" markers). */
export function overriddenKeys(overrides: Limits): string[] {
  return LIMIT_DEFS.map((d) => d.key).filter((k) => typeof overrides[k] === 'number');
}
