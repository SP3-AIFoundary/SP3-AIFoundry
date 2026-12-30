import { makeMeter, makeTotals, makeView } from './subscription.testing';
import { costText, formatBytes, meterLimitText, meterValue, pressing } from './subscription.text';

describe('subscription text', () => {
  it('formats storage and counts', () => {
    expect(formatBytes(5368709120)).toBe('5 GB');
    const storage = makeMeter({ key: 'max_storage_bytes', limit: 5368709120, used: 1073741824 });
    expect(meterValue(storage, storage.used ?? 0)).toBe('1 GB');
    expect(meterLimitText(storage)).toBe('5 GB');
    expect(meterLimitText(makeMeter({ limit: null }))).toBe('No limit');
    expect(meterLimitText(makeMeter({ key: 'requests_per_minute_per_user', limit: 3 }))).toBe('3 a minute for each person');
  });

  it('lists only meters at 80 percent or more, the reached ones first', () => {
    const view = makeView({
      limits: [makeMeter({ key: 'a', level: 'WARNING' }), makeMeter({ key: 'b', level: 'OK' }), makeMeter({ key: 'c', level: 'REACHED' }), makeMeter({ key: 'd', level: 'NONE' })],
    });
    expect(pressing(view).map((m) => m.key)).toEqual(['c', 'a']);
    expect(pressing(null)).toEqual([]);
  });

  it('says unknown, not zero, when no price applied', () => {
    expect(costText(makeTotals())).toBe('0.00072 USD');
    expect(costText(makeTotals({ estimatedCost: [], unknownCostRequests: 2 }))).toBe('Unknown');
    expect(costText(makeTotals({ estimatedCost: [], requests: 0 }))).toBe('-');
  });
});
