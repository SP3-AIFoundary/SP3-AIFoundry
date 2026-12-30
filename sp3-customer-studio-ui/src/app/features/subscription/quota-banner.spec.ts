import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { QuotaBanner } from './quota-banner';
import { QuotaStatusService } from './quota-status.service';
import { makeMeter, makeView } from './subscription.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
  const quota = TestBed.inject(QuotaStatusService);
  const fixture = TestBed.createComponent(QuotaBanner);
  fixture.detectChanges();
  return { quota, fixture, el: fixture.nativeElement as HTMLElement };
}

describe('QuotaBanner', () => {
  it('is empty while nothing presses', () => {
    const { quota, fixture, el } = setup();
    quota.view.set(makeView());
    fixture.detectChanges();
    expect(el.querySelector('.quota-banner')).toBeNull();
  });

  it('says in words that a limit is nearly used up', () => {
    const { quota, fixture, el } = setup();
    quota.view.set(makeView({ limits: [makeMeter({ label: 'Documents', key: 'max_documents', limit: 100, used: 85, percent: 85, level: 'WARNING' })] }));
    fixture.detectChanges();
    expect(el.textContent).toContain('nearly used up');
    expect(el.textContent).toContain('Documents: 85 of 100 (85%)');
    expect(el.querySelector('a')?.getAttribute('href')).toBe('/subscription');
  });

  it('says a limit is reached, and that a suspension pauses uploads and questions', () => {
    const { quota, fixture, el } = setup();
    quota.view.set(makeView({ status: 'SUSPENDED', limits: [makeMeter({ level: 'REACHED', used: 10, percent: 100 })] }));
    fixture.detectChanges();
    expect(el.textContent).toContain('is reached');
    expect(el.textContent).toContain('suspended');
    expect(el.querySelector('.quota-banner')?.getAttribute('data-level')).toBe('REACHED');
  });
});
