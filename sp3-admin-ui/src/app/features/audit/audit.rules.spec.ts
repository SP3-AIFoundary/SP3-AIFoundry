import { boundsToInputs, describeBound, describeDays, detailLines, isUuid, parseBounds, toPeriod } from './audit.rules';

describe('audit rules', () => {
  it('recognises UUIDs', () => {
    expect(isUuid('00000000-0000-0000-0000-00000000ad01')).toBe(true);
    expect(isUuid('nope')).toBe(false);
  });

  it('keeps empty period fields empty', () => {
    expect(toPeriod('', '')).toEqual({ from: undefined, to: undefined, error: null });
  });

  it('rejects a start after the end and a period over 92 days', () => {
    expect(toPeriod('2026-12-02T10:00', '2026-12-01T10:00').error).toContain('before');
    expect(toPeriod('2026-01-01T00:00', '2026-06-01T00:00').error).toContain('92');
    expect(toPeriod('2026-12-01T00:00', '2026-12-05T00:00').error).toBeNull();
  });

  it('parses bounds, treating empty as no bound', () => {
    const r = parseBounds({ conversationMin: '30', conversationMax: '', usageMin: '', usageMax: '365' });
    expect(r.bounds).toEqual({ conversation: { minDays: 30, maxDays: null }, usageRecord: { minDays: null, maxDays: 365 } });
  });

  it('flags bad bounds', () => {
    const r = parseBounds({ conversationMin: '90', conversationMax: '30', usageMin: '0', usageMax: 'x' });
    expect(r.bounds).toBeNull();
    expect(r.errors.conversationMin).toContain('minimum');
    expect(r.errors.usageMin).toBeDefined();
    expect(r.errors.usageMax).toBeDefined();
  });

  it('round-trips bounds to inputs', () => {
    const b = { conversation: { minDays: 1, maxDays: null }, usageRecord: { minDays: null, maxDays: 9 } };
    expect(parseBounds(boundsToInputs(b)).bounds).toEqual(b);
  });

  it('describes bounds, days and details', () => {
    expect(describeBound({ minDays: null, maxDays: null })).toBe('No bound');
    expect(describeBound({ minDays: 1, maxDays: 5 })).toBe('1 to 5 days');
    expect(describeDays(null)).toContain('Kept');
    expect(detailLines({ a: 1, b: { c: 2 } })).toEqual(['a: 1', 'b: {"c":2}']);
  });
});
