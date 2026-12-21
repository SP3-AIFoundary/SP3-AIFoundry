import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, makeLoginResponse, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { ChangePasswordPage } from './change-password.page';

@Component({ template: '' })
class Stub {}

async function setup(mustChange = false) {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'change-password', component: ChangePasswordPage }, { path: 'login', component: Stub }]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const http = TestBed.inject(HttpTestingController);
  TestBed.inject(SessionService).login('ada@sp3.test', 'initial-pass-123').subscribe();
  http.expectOne('/api/v1/auth/login').flush(makeLoginResponse({ user: { mustChangePassword: mustChange } }));
  const harness = await RouterTestingHarness.create();
  await harness.navigateByUrl('/change-password', ChangePasswordPage);
  const el = harness.routeNativeElement as HTMLElement;
  const q = <T extends HTMLElement>(sel: string) => el.querySelector<T>(sel) as T;
  return { harness, http, el, q };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

function fill(q: <T extends HTMLElement>(s: string) => T, current = 'initial-pass-123', next = 'brand-new-pass-456', confirm = next): void {
  setValue(q<HTMLInputElement>('#p-current'), current);
  setValue(q<HTMLInputElement>('#p-new'), next);
  setValue(q<HTMLInputElement>('#p-confirm'), confirm);
}

describe('ChangePasswordPage', () => {
  it('explains why the change is mandatory for an initial password', async () => {
    const { harness, el } = await setup(true);
    await settle(harness);
    expect(el.textContent).toContain('You must choose a new one');
  });

  it('does not nag a user who chose to change the password', async () => {
    const { harness, el } = await setup(false);
    await settle(harness);
    expect(el.textContent).not.toContain('You must choose a new one');
  });

  it('checks the repeated password and reuse before sending anything', async () => {
    const { harness, http, el, q } = await setup();
    fill(q, 'initial-pass-123', 'brand-new-pass-456', 'something-else-789');
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/auth/change-password');
    expect(el.querySelector('#p-confirm-err')?.textContent).toContain('do not match');

    fill(q, 'initial-pass-123', 'initial-pass-123', 'initial-pass-123');
    await settle(harness);
    expect(el.querySelector('#p-new-err')?.textContent).toContain('different from the current');
  });

  it('changes the password, ends the local session and asks for a fresh sign-in', async () => {
    const { harness, http, q } = await setup(true);
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    const req = http.expectOne('/api/v1/auth/change-password');
    expect(req.request.body).toEqual({ currentPassword: 'initial-pass-123', newPassword: 'brand-new-pass-456' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(TestBed.inject(SessionService).user()).toBeNull();
    expect(TestBed.inject(Router).url).toBe('/login');
    expect(TestBed.inject(NoticeService).current()?.kind).toBe('success');
  });

  it('shows a wrong current password on that field', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/change-password').flush(apiError('INVALID_CURRENT_PASSWORD'), { status: 400, statusText: 'Bad Request' });
    await settle(harness);
    expect(el.querySelector('#p-current-err')?.textContent).toContain('current password is incorrect');
    expect(TestBed.inject(Router).url).toBe('/change-password');
  });

  it('shows the server policy message on the new-password field', async () => {
    const { harness, http, el, q } = await setup();
    fill(q, 'initial-pass-123', 'short-pass-1');
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http
      .expectOne('/api/v1/auth/change-password')
      .flush(apiError('VALIDATION_FAILED', 'The request is invalid.', [{ field: 'newPassword', message: 'Must be at least 12 characters.' }]), {
        status: 400,
        statusText: 'Bad Request',
      });
    await settle(harness);
    expect(el.querySelector('#p-new-err')?.textContent).toContain('at least 12 characters');
    expect(el.querySelector('.banner')).toBeNull();
  });
});
