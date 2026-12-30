import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText } from '../../../testing/helpers';
import { QuotaStatusService } from './quota-status.service';
import { SubscriptionPage } from './subscription.page';
import { makeMeter, makeView } from './subscription.testing';

const URL = '/api/v1/subscription';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(SubscriptionPage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('SubscriptionPage', () => {
  it('shows the plan, the period and each limit with its status in words', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL).flush(
      makeView({
        limits: [
          makeMeter({ label: 'Documents', key: 'max_documents', limit: 100, used: 85, percent: 85, level: 'WARNING' }),
          makeMeter({ label: 'Storage', key: 'max_storage_bytes', limit: 5368709120, used: 1073741824, percent: 20, level: 'OK' }),
          makeMeter({ label: 'Assistants', key: 'max_assistants', limit: null, used: 3, percent: null, level: 'NONE' }),
          makeMeter({ label: 'Requests', key: 'requests_per_minute_per_user', limit: 5, used: null, percent: null, level: 'OK' }),
        ],
      }),
    );
    await settle();
    expect(el.textContent).toContain('Default');
    expect(el.textContent).toContain('2026-12-01');
    expect(el.textContent).toContain('Nearly used up');
    expect(el.textContent).toContain('1 GB');
    expect(el.textContent).toContain('5 GB');
    expect(el.textContent).toContain('No limit');
    expect(el.querySelectorAll('progress').length).toBe(2);
  });

  it('says a suspended subscription pauses uploads and questions', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL).flush(makeView({ status: 'SUSPENDED' }));
    await settle();
    expect(el.textContent).toContain('suspended');
    expect(el.textContent).toContain('Reading and deleting still work');
  });

  it('updates the shared plan state so the banner matches', async () => {
    const { http, settle } = setup();
    http.expectOne(URL).flush(makeView({ status: 'SUSPENDED' }));
    await settle();
    expect(TestBed.inject(QuotaStatusService).suspended()).toBe(true);
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup();
    http.expectOne(URL).flush(apiError('SERVER_ERROR', 'x', [], 'trace-8'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-8');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(URL).flush(makeView());
    await settle();
    expect(el.textContent).toContain('Default');
  });
});
