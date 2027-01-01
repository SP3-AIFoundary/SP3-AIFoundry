import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText } from '../../../testing/helpers';
import { AuditEntry } from './audit.models';
import { AuditPage } from './audit.page';

const LIST = (r: { url: string }) => r.url === '/api/v1/audit-logs';

const entry = (o: Partial<AuditEntry> = {}): AuditEntry => ({
  auditId: 'a1',
  occurredAt: '2026-12-02T10:00:00Z',
  actorUserId: 'u1',
  actorName: 'Olga Owner',
  actorKind: 'USER',
  action: 'DOCUMENT_DELETED',
  resourceType: 'DOCUMENT',
  resourceId: 'd1',
  outcome: 'SUCCESS',
  details: { versions: 2 },
  traceId: 't1',
  ...o,
});

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(AuditPage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('AuditPage (Studio)', () => {
  it('lists entries with the outcome as words and loads older ones', async () => {
    const { http, el, settle } = setup();
    http.expectOne('/api/v1/audit-logs/actions').flush({ actions: ['DOCUMENT_DELETED'] });
    http.expectOne(LIST).flush({ items: [entry()], nextCursor: 'c1', from: '', to: '', limit: 50 });
    await settle();
    expect(el.textContent).toContain('Olga Owner');
    expect(el.textContent).toContain('Succeeded');
    expect(el.querySelector('.badge')?.getAttribute('data-outcome')).toBe('SUCCESS');
    buttonByText(el, 'Show older entries')?.click();
    const more = http.expectOne((r) => LIST(r) && r.params.get('cursor') === 'c1');
    more.flush({ items: [entry({ auditId: 'a2', outcome: 'DENIED' })], nextCursor: null, from: '', to: '', limit: 50 });
    await settle();
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(buttonByText(el, 'Show older entries')).toBeUndefined();
  });

  it('does not search with an invalid period', async () => {
    const { http, el, settle } = setup();
    http.expectOne('/api/v1/audit-logs/actions').flush({ actions: [] });
    http.expectOne(LIST).flush({ items: [], nextCursor: null, from: '', to: '', limit: 50 });
    await settle();
    const from = el.querySelector('#a-from') as HTMLInputElement;
    const to = el.querySelector('#a-to') as HTMLInputElement;
    from.value = '2026-12-02T10:00';
    from.dispatchEvent(new Event('input'));
    to.value = '2026-12-01T10:00';
    to.dispatchEvent(new Event('input'));
    el.querySelector('form')?.dispatchEvent(new Event('submit'));
    await settle();
    http.expectNone(LIST);
    expect(el.textContent).toContain('The start must be before the end');
  });

  it('shows an error with the trace reference', async () => {
    const { http, el, settle } = setup();
    http.expectOne('/api/v1/audit-logs/actions').flush({ actions: [] });
    http.expectOne(LIST).flush(apiError('SERVER_ERROR', 'x', [], 'trace-9'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-9');
  });
});
