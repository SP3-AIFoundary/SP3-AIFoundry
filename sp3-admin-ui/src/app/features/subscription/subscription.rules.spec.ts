import { describeLimit, formatBytes, limitsToInputs, overriddenKeys, parseLimitInputs } from './subscription.rules';

describe('subscription rules', () => {
  it('turns typed text into limits and treats blank as no limit', () => {
    const r = parseLimitInputs({ values: { max_users: ' 25 ', max_documents: '', monthly_input_tokens: '0' }, overage: 'ALLOW' });
    expect(r.errors).toEqual({});
    expect(r.limits).toEqual({ max_users: 25, monthly_input_tokens: 0, overage_policy: 'ALLOW' });
  });

  it('reports every bad entry by limit key', () => {
    const r = parseLimitInputs({ values: { max_users: '-1', max_documents: '1.5', max_assistants: 'abc', max_storage_bytes: '1000000000000000' }, overage: '' });
    expect(Object.keys(r.errors).sort()).toEqual(['max_assistants', 'max_documents', 'max_storage_bytes', 'max_users']);
    expect(r.limits).toEqual({});
  });

  it('leaves overage out when it is left to the plan', () => {
    expect(parseLimitInputs({ values: {}, overage: '' }).limits).toEqual({});
  });

  it('turns limits back into text, ignoring unknown keys', () => {
    const i = limitsToInputs({ max_users: 5, overage_policy: 'BLOCK', future_key: 9 });
    expect(i.values).toEqual({ max_users: '5' });
    expect(i.overage).toBe('BLOCK');
    expect(limitsToInputs(null)).toEqual({ values: {}, overage: '' });
  });

  it('shows storage in a readable unit and others as plain numbers', () => {
    expect(formatBytes(5368709120)).toBe('5 GB');
    expect(formatBytes(512)).toBe('512 bytes');
    expect(describeLimit('max_storage_bytes', { max_storage_bytes: 5368709120 })).toBe('5 GB (5,368,709,120 bytes)');
    expect(describeLimit('max_users', { max_users: 1000 })).toBe('1,000');
    expect(describeLimit('max_users', {})).toBe('No limit');
  });

  it('lists overridden keys', () => {
    expect(overriddenKeys({ max_users: 3, overage_policy: 'ALLOW' })).toEqual(['max_users']);
  });
});
