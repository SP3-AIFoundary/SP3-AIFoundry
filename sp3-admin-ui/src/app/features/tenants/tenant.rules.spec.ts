import { FormControl } from '@angular/forms';
import { STATUS_LABEL, TENANT_STATUSES, reasonRequired, transitionLabel } from './tenant.status';
import { EMAIL_PATTERN, SLUG_PATTERN, notBlank } from './tenant.validation';

describe('slug and e-mail patterns (mirror of the API rules)', () => {
  it('accepts valid slugs', () => {
    for (const s of ['acme', 'acme-corp', 'a1b', 'abc-123-def']) {
      expect(SLUG_PATTERN.test(s)).toBe(true);
    }
  });

  it('rejects invalid slugs', () => {
    for (const s of ['AB-Upper', '-leading', 'trailing-', 'double--dash', 'has space', 'under_score', 'ünï']) {
      expect(SLUG_PATTERN.test(s)).toBe(false);
    }
  });

  it('validates e-mail shape', () => {
    expect(EMAIL_PATTERN.test('a@b.co')).toBe(true);
    for (const e of ['a@b', 'a b@c.co', '@b.co', 'a@@b.co']) {
      expect(EMAIL_PATTERN.test(e)).toBe(false);
    }
  });
});

describe('notBlank', () => {
  it('flags whitespace-only values but not empty (required handles that) or real text', () => {
    expect(notBlank(new FormControl('   '))).toEqual({ blank: true });
    expect(notBlank(new FormControl(''))).toBeNull();
    expect(notBlank(new FormControl(' x '))).toBeNull();
  });
});

describe('status helpers', () => {
  it('labels every status', () => {
    for (const s of TENANT_STATUSES) {
      expect(STATUS_LABEL[s].length).toBeGreaterThan(0);
    }
  });

  it('requires a reason only for SUSPENDED and CLOSED', () => {
    expect(reasonRequired('SUSPENDED')).toBe(true);
    expect(reasonRequired('CLOSED')).toBe(true);
    expect(reasonRequired('ACTIVE')).toBe(false);
    expect(reasonRequired('PENDING')).toBe(false);
  });

  it('words transitions', () => {
    expect(transitionLabel('PENDING', 'ACTIVE')).toBe('Activate');
    expect(transitionLabel('SUSPENDED', 'ACTIVE')).toBe('Reactivate');
    expect(transitionLabel('ACTIVE', 'SUSPENDED')).toBe('Suspend');
    expect(transitionLabel('ACTIVE', 'CLOSED')).toBe('Close tenant');
  });
});
