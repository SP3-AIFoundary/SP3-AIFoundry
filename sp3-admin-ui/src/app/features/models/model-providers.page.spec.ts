import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { ModelProvidersPage } from './model-providers.page';
import { makeProvider } from './model.testing';

const LIST = '/api/v1/platform/model-providers';

function setup(permissions = ['PLATFORM_MODEL_READ', 'PLATFORM_MODEL_MANAGE']) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(ModelProvidersPage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('ModelProvidersPage', () => {
  it('lists providers with approval and secret state, never a secret value', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([
      makeProvider(),
      makeProvider({ providerId: 'p2', code: 'GEMINI', name: 'Gemini', approved: true, approvedAt: '2026-12-02T10:00:00Z', secretConfigured: true, secretReference: 'projects/demo/secrets/gemini', status: 'ACTIVE' }),
    ]);
    await settle();
    expect(el.textContent).toContain('Not approved');
    expect(el.textContent).toContain('Not set');
    expect(el.textContent).toContain('projects/demo/secrets/gemini');
    expect(el.querySelectorAll('section.card h2').length).toBeGreaterThanOrEqual(3);
  });

  it('shows empty and error states', async () => {
    const a = setup();
    a.http.expectOne(LIST).flush([]);
    await a.settle();
    expect(a.el.textContent).toContain('No providers yet');
    TestBed.resetTestingModule();

    const b = setup();
    b.http.expectOne(LIST).flush(apiError('FORBIDDEN', 'no', [], 'trace-9'), { status: 403, statusText: 'Forbidden' });
    await b.settle();
    expect(b.el.textContent).toContain('trace-9');
  });

  it('is read only without the manage permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_MODEL_READ']);
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    expect(el.querySelector('#pv-code')).toBeNull();
    expect(buttonByText(el, 'Activate')).toBeUndefined();
    expect(buttonByText(el, 'Record approval')).toBeUndefined();
  });

  it('refuses an invalid provider code without calling the API', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([]);
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#pv-code') as HTMLInputElement, 'open ai');
    setValue(el.querySelector<HTMLInputElement>('#pv-name') as HTMLInputElement, 'OpenAI');
    buttonByText(el, 'Register provider')?.click();
    await settle();
    http.expectNone((r) => r.method === 'POST');
    expect(el.textContent).toContain('capital letters');
  });

  it('registers a provider', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([]);
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#pv-code') as HTMLInputElement, 'OPENAI');
    setValue(el.querySelector<HTMLInputElement>('#pv-name') as HTMLInputElement, ' OpenAI ');
    buttonByText(el, 'Register provider')?.click();
    const req = http.expectOne((r) => r.method === 'POST' && r.url === LIST);
    expect(req.request.body).toEqual({ code: 'OPENAI', name: 'OpenAI' });
    req.flush(makeProvider());
    await settle();
    expect(el.textContent).toContain('was registered');
    expect(el.textContent).toContain('OPENAI');
  });

  it('records an approval with If-Match and shows it', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    buttonByText(el, 'Record approval')?.click();
    await settle();
    setValue(el.querySelector<HTMLTextAreaElement>('textarea') as HTMLTextAreaElement, ' terms reviewed ');
    el.querySelector('form[aria-label="Record approval of OpenAI"]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne('/api/v1/platform/model-providers/p1/approval');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({ note: 'terms reviewed' });
    req.flush(makeProvider({ approved: true, approvedAt: '2026-12-10T10:00:00Z', approvalNote: 'terms reviewed', version: 4 }));
    await settle();
    expect(el.textContent).toContain('Approval recorded');
    expect(el.textContent).toContain('terms reviewed');
  });

  it('sends the secret reference and clears the field at once', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    buttonByText(el, 'Set secret reference')?.click();
    await settle();
    const input = el.querySelector<HTMLInputElement>('#sr-p1') as HTMLInputElement;
    setValue(input, ' projects/demo/secrets/openai ');
    el.querySelector('form[aria-label="Secret reference of OpenAI"]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne('/api/v1/platform/model-providers/p1/secret-reference');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ secretReference: 'projects/demo/secrets/openai' });
    expect(input.value).toBe('');
    req.flush(makeProvider({ secretConfigured: true, secretReference: 'projects/demo/secrets/openai', version: 4 }));
    await settle();
    expect(el.textContent).toContain('Secret reference saved');
  });

  it('does not echo a rejected secret value', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    buttonByText(el, 'Set secret reference')?.click();
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#sr-p1') as HTMLInputElement, 'sk-live-not-a-name');
    el.querySelector('form[aria-label="Secret reference of OpenAI"]')?.dispatchEvent(new Event('submit'));
    http
      .expectOne('/api/v1/platform/model-providers/p1/secret-reference')
      .flush(apiError('VALIDATION_FAILED', 'The secret reference has an invalid format.', [{ field: 'secretReference', message: 'invalid' }]), { status: 400, statusText: 'Bad Request' });
    await settle();
    expect(el.textContent).toContain('invalid format');
    expect(el.textContent).not.toContain('sk-live-not-a-name');
    expect((el.querySelector('#sr-p1') as HTMLInputElement | null)?.value ?? '').toBe('');
  });

  it('explains why activation is refused', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    buttonByText(el, 'Activate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    http.expectOne('/api/v1/platform/model-providers/p1/status').flush(apiError('PROVIDER_NOT_APPROVED', 'x'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('Record the approval');
  });

  it('needs confirmation to disable, and cancel sends nothing', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider({ status: 'ACTIVE', approved: true, secretConfigured: true, secretReference: 'projects/d/secrets/k' })]);
    await settle();
    buttonByText(el, 'Disable')?.click();
    await settle();
    buttonByText(el, 'Cancel')?.click();
    await settle();
    http.expectNone((r) => r.method === 'PATCH');
    buttonByText(el, 'Disable')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    const req = http.expectOne('/api/v1/platform/model-providers/p1/status');
    expect(req.request.body).toEqual({ status: 'DISABLED' });
    req.flush(makeProvider({ status: 'DISABLED', version: 4 }));
    await settle();
    expect(el.textContent).toContain('is now disabled');
  });

  it('reloads after a version conflict', async () => {
    const { http, el, settle } = setup();
    http.expectOne(LIST).flush([makeProvider()]);
    await settle();
    buttonByText(el, 'Activate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    http.expectOne('/api/v1/platform/model-providers/p1/status').flush(apiError('PROVIDER_VERSION_CONFLICT', 'stale'), { status: 409, statusText: 'Conflict' });
    http.expectOne(LIST).flush([makeProvider({ version: 9 })]);
    await settle();
    expect(el.textContent).toContain('Someone else changed this provider');
  });
});
