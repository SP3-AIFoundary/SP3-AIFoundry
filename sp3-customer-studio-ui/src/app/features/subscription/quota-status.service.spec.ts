import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { REFRESH_MILLIS, QuotaStatusService } from './quota-status.service';
import { makeMeter, makeView } from './subscription.testing';

const URL = '/api/v1/subscription';

function setup(permissions: string[]) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  return { service: TestBed.inject(QuotaStatusService), http: TestBed.inject(HttpTestingController) };
}

describe('QuotaStatusService', () => {
  it('asks nothing of people without the permission', () => {
    const { service, http } = setup(['TENANT_KB_READ']);
    service.refresh();
    http.expectNone(URL);
    expect(service.visible()).toBe(false);
  });

  it('shows a warning from 80 percent and a reached limit as such', () => {
    const { service, http } = setup(['TENANT_SUBSCRIPTION_READ']);
    service.refresh(1000);
    http.expectOne(URL).flush(makeView({ limits: [makeMeter({ level: 'WARNING', percent: 85 })] }));
    expect(service.visible()).toBe(true);
    expect(service.pressing().length).toBe(1);
  });

  it('shows nothing while every limit is comfortable', () => {
    const { service, http } = setup(['TENANT_SUBSCRIPTION_READ']);
    service.refresh(1000);
    http.expectOne(URL).flush(makeView());
    expect(service.visible()).toBe(false);
  });

  it('shows a suspended subscription even with no limit pressing', () => {
    const { service, http } = setup(['TENANT_SUBSCRIPTION_READ']);
    service.refresh(1000);
    http.expectOne(URL).flush(makeView({ status: 'SUSPENDED' }));
    expect(service.suspended()).toBe(true);
    expect(service.visible()).toBe(true);
  });

  it('does not ask again within a minute unless forced', () => {
    const { service, http } = setup(['TENANT_SUBSCRIPTION_READ']);
    service.refresh(1000);
    http.expectOne(URL).flush(makeView());
    service.refresh(1000 + REFRESH_MILLIS - 1);
    http.expectNone(URL);
    service.refresh(1000 + REFRESH_MILLIS);
    http.expectOne(URL).flush(makeView());
    service.refresh(1000 + REFRESH_MILLIS + 1, true);
    http.expectOne(URL).flush(makeView());
  });

  it('stays quiet when the request fails, and can be cleared', () => {
    const { service, http } = setup(['TENANT_SUBSCRIPTION_READ']);
    service.refresh(1000);
    http.expectOne(URL).flush({ code: 'X' }, { status: 500, statusText: 'Server Error' });
    expect(service.visible()).toBe(false);
    service.refresh(1001);
    http.expectOne(URL).flush(makeView({ status: 'SUSPENDED' }));
    service.clear();
    expect(service.view()).toBeNull();
  });
});
