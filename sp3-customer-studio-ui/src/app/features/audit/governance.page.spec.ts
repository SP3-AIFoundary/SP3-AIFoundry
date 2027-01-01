import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { LegalHoldView, RetentionView } from './audit.models';
import { GovernancePage } from './governance.page';

const RET = '/api/v1/governance/retention';
const HOLD = '/api/v1/governance/legal-hold';

const retention = (o: Partial<RetentionView> = {}): RetentionView => ({
  conversationDays: null,
  usageRecordDays: null,
  bounds: { conversation: { minDays: 30, maxDays: null }, usageRecord: { minDays: null, maxDays: null } },
  version: 0,
  updatedAt: null,
  note: '',
  ...o,
});
const hold = (o: Partial<LegalHoldView> = {}): LegalHoldView => ({
  active: false,
  reason: null,
  placedAt: null,
  placedByName: null,
  liftedAt: null,
  liftedByName: null,
  version: 0,
  note: '',
  ...o,
});

async function setup(permissions = ['TENANT_GOVERNANCE_MANAGE'], r = retention(), h = hold()) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(GovernancePage);
  fixture.detectChanges();
  http.expectOne(RET).flush(r);
  http.expectOne(HOLD).flush(h);
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  await settle();
  return { http, el, settle };
}

describe('GovernancePage', () => {
  it('says that empty periods keep everything and shows the platform bounds', async () => {
    const { el } = await setup(['TENANT_GOVERNANCE_READ']);
    expect(el.textContent).toContain('Kept, never deleted automatically');
    expect(el.textContent).toContain('at least 30 days');
    expect(buttonByText(el, 'Change periods')).toBeUndefined();
    expect(buttonByText(el, 'Place legal hold')).toBeUndefined();
  });

  it('checks the platform bound before saving, then sends If-Match "0" for the first set', async () => {
    const { http, el, settle } = await setup();
    buttonByText(el, 'Change periods')?.click();
    await settle();
    setValue(el.querySelector('#g-conv') as HTMLInputElement, '10');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    expect(el.textContent).toContain('at least 30 days');
    http.expectNone(RET);
    setValue(el.querySelector('#g-conv') as HTMLInputElement, '90');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(RET);
    expect(req.request.headers.get('If-Match')).toBe('"0"');
    expect(req.request.body).toEqual({ conversationDays: 90, usageRecordDays: null });
    req.flush(retention({ conversationDays: 90, version: 1 }));
    await settle();
    expect(el.textContent).toContain('90 days');
    expect(el.textContent).toContain('retention periods were saved');
  });

  it('needs a reason for a legal hold', async () => {
    const { http, el, settle } = await setup();
    buttonByText(el, 'Place legal hold')?.click();
    await settle();
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    expect(el.textContent).toContain('A reason is required');
    http.expectNone(HOLD);
    setValue(el.querySelector('textarea') as HTMLTextAreaElement, 'Case 42');
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(HOLD);
    expect(req.request.body).toEqual({ active: true, reason: 'Case 42' });
    req.flush(hold({ active: true, reason: 'Case 42', version: 1, placedByName: 'Olga' }));
    await settle();
    expect(el.textContent).toContain('Olga');
  });

  it('lifts a hold and shows a conflict in words', async () => {
    const { http, el, settle } = await setup(['TENANT_GOVERNANCE_MANAGE'], retention(), hold({ active: true, reason: 'x', version: 2 }));
    buttonByText(el, 'Lift legal hold')?.click();
    await settle();
    buttonByText(el, 'Lift legal hold')?.click();
    const req = http.expectOne(HOLD);
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    req.flush(apiError('GOVERNANCE_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('Someone else changed this');
  });
});
