import { describeBound, describeDays, detailLines, parseRetention, toPeriod } from './audit.rules';

const NONE = { minDays: null, maxDays: null };

describe('audit rules', () => {
  it('keeps empty period fields empty and checks the limits', () => {
    expect(toPeriod('', '')).toEqual({ from: undefined, to: undefined, error: null });
    expect(toPeriod('2026-12-02T10:00', '2026-12-01T10:00').error).toContain('before');
    expect(toPeriod('2026-01-01T00:00', '2026-06-01T00:00').error).toContain('92');
  });

  it('treats empty retention as keep forever', () => {
    expect(parseRetention({ conversationDays: '', usageRecordDays: ' ' }, NONE, NONE).body).toEqual({ conversationDays: null, usageRecordDays: null });
  });

  it('parses whole days and enforces the platform bounds', () => {
    const bounds = { minDays: 30, maxDays: 365 };
    expect(parseRetention({ conversationDays: '90', usageRecordDays: '400' }, bounds, bounds).errors.usageRecordDays).toContain('at most 365');
    expect(parseRetention({ conversationDays: '10', usageRecordDays: '' }, bounds, NONE).errors.conversationDays).toContain('at least 30');
    expect(parseRetention({ conversationDays: '90', usageRecordDays: '' }, bounds, NONE).body?.conversationDays).toBe(90);
  });

  it('rejects text, zero and decimals', () => {
    for (const bad of ['abc', '0', '1.5', '-3']) {
      expect(parseRetention({ conversationDays: bad, usageRecordDays: '' }, NONE, NONE).errors.conversationDays).toBeDefined();
    }
  });

  it('describes bounds, days and details', () => {
    expect(describeBound(NONE)).toContain('no limit');
    expect(describeBound({ minDays: 1, maxDays: 5 })).toBe('1 to 5 days');
    expect(describeDays(null)).toContain('never');
    expect(detailLines({ a: 1, b: { c: 2 } })).toEqual(['a: 1', 'b: {"c":2}']);
  });
});
