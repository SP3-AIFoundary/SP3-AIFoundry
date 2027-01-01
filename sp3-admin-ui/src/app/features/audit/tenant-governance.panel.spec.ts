import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makeSessionUser, makeTenant, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { TenantGovernance } from './audit.models';
import { TenantGovernancePanel } from './tenant-governance.panel';

const URL = '/api/v1/platform/tenants/abc/governance';
const HOLD = '/api/v1/platform/tenants/abc/legal-hold';

function gov(active = false, version = 0): TenantGovernance {
  return {
    retention: {
      conversationDays: 90,
      usageRecordDays: null,
      bounds: { conversation: { minDays: 30, maxDays: null }, usageRecord: { minDays: null, maxDays: null } },
      version: 1,
      updatedAt: null,
      note: '',
    },
    legalHold: {
      active,
      reason: active ? 'Case 42' : null,
      placedAt: active ? '2026-12-01T10:00:00Z' : null,
      placedByName: active ? 'Ops' : null,
      liftedAt: null,
      liftedByName: null,
      version,
      note: '',
    },
  };
}

function setup(permissions = ['PLATFORM_GOVERNANCE_MANAGE']) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(TenantGovernancePanel);
  fixture.componentRef.setInput('tenant', makeTenant({ status: 'ACTIVE' }));
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('TenantGovernancePanel', () => {
  it('shows nothing and calls nothing without a platform governance or audit permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_TENANT_READ']);
    await settle();
    http.expectNone(URL);
    expect(el.textContent?.trim()).toBe('');
  });

  it('shows the hold and retention, read only for audit readers', async () => {
    const { http, el, settle } = setup(['PLATFORM_AUDIT_READ']);
    http.expectOne(URL).flush(gov(true, 2));
    await settle();
    expect(el.textContent).toContain('Case 42');
    expect(el.textContent).toContain('90 days');
    expect(buttonByText(el, 'Lift legal hold')).toBeUndefined();
  });

  it('needs a reason before placing a hold, then sends If-Match with the version', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL).flush(gov(false, 0));
    await settle();
    buttonByText(el, 'Place legal hold')?.click();
    await settle();
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    expect(el.textContent).toContain('A reason is required');
    setValue(el.querySelector('textarea') as HTMLTextAreaElement, 'Case 42');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(HOLD);
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"0"');
    expect(req.request.body).toEqual({ active: true, reason: 'Case 42' });
    req.flush(gov(true, 1).legalHold);
    await settle();
    expect(el.textContent).toContain('legal hold was placed');
  });

  it('lifts a hold after confirmation and shows a conflict hint', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL).flush(gov(true, 3));
    await settle();
    buttonByText(el, 'Lift legal hold')?.click();
    await settle();
    buttonByText(el, 'Lift legal hold')?.click();
    const req = http.expectOne(HOLD);
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    req.flush(apiError('LEGAL_HOLD_NOT_ACTIVE'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('No legal hold is active');
  });
});
