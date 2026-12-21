import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, setValue } from '../../../testing/helpers';
import { NoticeService } from '../../shared/notice.service';
import { AcceptInvitationPage } from './accept-invitation.page';

@Component({ template: '' })
class Stub {}

async function setup(url = '/accept-invitation?token=secret-token-1') {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'accept-invitation', component: AcceptInvitationPage }, { path: 'login', component: Stub }]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, AcceptInvitationPage);
  const el = harness.routeNativeElement as HTMLElement;
  const q = <T extends HTMLElement>(sel: string) => el.querySelector<T>(sel) as T;
  return { harness, http, el, q };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

function fill(q: <T extends HTMLElement>(s: string) => T, password = 'brand-new-pass-456', confirm = password): void {
  setValue(q<HTMLInputElement>('#a-password'), password);
  setValue(q<HTMLInputElement>('#a-confirm'), confirm);
}

describe('AcceptInvitationPage', () => {
  it('removes the token from the address bar right away but still uses it', async () => {
    const { harness, http, q } = await setup();
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/accept-invitation');
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    const req = http.expectOne('/api/v1/auth/invitations/accept');
    expect(req.request.body).toEqual({ token: 'secret-token-1', password: 'brand-new-pass-456' });
    expect(req.request.headers.has('Authorization')).toBe(false);
  });

  it('activates the account and sends the user to sign in', async () => {
    const { harness, http, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/invitations/accept').flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/login');
    expect(TestBed.inject(NoticeService).current()?.kind).toBe('success');
  });

  it('refuses mismatching passwords locally', async () => {
    const { harness, http, el, q } = await setup();
    fill(q, 'brand-new-pass-456', 'different-pass-789');
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/auth/invitations/accept');
    expect(el.querySelector('#a-confirm-err')?.textContent).toContain('do not match');
  });

  it('shows the server password policy on the password field', async () => {
    const { harness, http, el, q } = await setup();
    fill(q, 'short-pass-1');
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http
      .expectOne('/api/v1/auth/invitations/accept')
      .flush(apiError('VALIDATION_FAILED', 'The request is invalid.', [{ field: 'password', message: 'Must be at least 12 characters.' }]), {
        status: 400,
        statusText: 'Bad Request',
      });
    await settle(harness);
    expect(el.querySelector('#a-password-err')?.textContent).toContain('at least 12 characters');
    expect(el.querySelector('form')).not.toBeNull();
  });

  it('shows one message for an invalid, used or expired invitation', async () => {
    const { harness, http, el, q } = await setup();
    fill(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/auth/invitations/accept').flush(apiError('INVITATION_INVALID'), { status: 400, statusText: 'Bad Request' });
    await settle(harness);
    expect(el.textContent).toContain('This invitation cannot be used');
    expect(el.querySelector('form')).toBeNull();
  });

  it('shows the same message at once when the link has no token', async () => {
    const { harness, http, el } = await setup('/accept-invitation');
    await settle(harness);
    expect(el.textContent).toContain('This invitation cannot be used');
    http.expectNone('/api/v1/auth/invitations/accept');
  });
});
