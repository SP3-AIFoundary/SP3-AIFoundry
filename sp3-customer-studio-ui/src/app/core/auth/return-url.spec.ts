import { safeReturnUrl } from './return-url';

describe('safeReturnUrl', () => {
  it('accepts in-app paths including query strings', () => {
    expect(safeReturnUrl('/knowledge-bases')).toBe('/knowledge-bases');
    expect(safeReturnUrl('/knowledge-bases?status=ACTIVE&page=2')).toBe('/knowledge-bases?status=ACTIVE&page=2');
  });

  it.each([
    ['absolute URL', 'https://evil.example/phish'],
    ['protocol-relative URL', '//evil.example'],
    ['backslash trick', '/\\evil.example'],
    ['javascript scheme', 'javascript:alert(1)'],
    ['control character', '/knowledge-bases\nSet-Cookie: x=1'],
    ['relative path', 'tenants'],
    ['empty', ''],
  ])('refuses %s', (_name, value) => {
    expect(safeReturnUrl(value)).toBeNull();
  });

  it('refuses null, undefined and the pages that would loop', () => {
    expect(safeReturnUrl(null)).toBeNull();
    expect(safeReturnUrl(undefined)).toBeNull();
    expect(safeReturnUrl('/login?returnUrl=%2Ftenants')).toBeNull();
    expect(safeReturnUrl('/change-password')).toBeNull();
    expect(safeReturnUrl('/accept-invitation?token=x')).toBeNull();
  });

  it('refuses very long values', () => {
    expect(safeReturnUrl('/' + 'a'.repeat(2001))).toBeNull();
  });
});
