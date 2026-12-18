import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { ModelCataloguePage } from './model-catalogue.page';
import { makeModel, makeProvider } from './model.testing';

const MODELS = (r: { url: string }) => r.url === '/api/v1/platform/models';
const PROVIDERS = '/api/v1/platform/model-providers';

function setup(permissions = ['PLATFORM_MODEL_READ', 'PLATFORM_MODEL_MANAGE']) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(ModelCataloguePage);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

async function loaded(items = [makeModel()], permissions?: string[]) {
  const s = setup(permissions);
  s.http.expectOne(PROVIDERS).flush([makeProvider()]);
  s.http.expectOne(MODELS).flush(makePage(items));
  await s.settle();
  return s;
}

describe('ModelCataloguePage', () => {
  it('lists models with capabilities and states that no price is set', async () => {
    const { el } = await loaded();
    expect(el.textContent).toContain('Chat Model One');
    expect(el.textContent).toContain('Chat, Streaming');
    expect(el.textContent).toContain('Not set');
  });

  it('shows empty and error states', async () => {
    const a = await loaded([]);
    expect(a.el.textContent).toContain('No models found');
    TestBed.resetTestingModule();

    const b = setup();
    b.http.expectOne(PROVIDERS).flush([]);
    b.http.expectOne(MODELS).flush(apiError('FORBIDDEN', 'no', [], 'trace-7'), { status: 403, statusText: 'Forbidden' });
    await b.settle();
    expect(b.el.textContent).toContain('trace-7');
  });

  it('is read only without the manage permission', async () => {
    const { el } = await loaded([makeModel()], ['PLATFORM_MODEL_READ']);
    expect(el.querySelector('#mc-code')).toBeNull();
    expect(buttonByText(el, 'Activate')).toBeUndefined();
    expect(buttonByText(el, 'Edit price estimate')).toBeUndefined();
  });

  it('applies filters from the first page', async () => {
    const { http, el, settle } = await loaded();
    (el.querySelector('#mf-status') as HTMLSelectElement).value = 'ACTIVE';
    (el.querySelector('#mf-purpose') as HTMLSelectElement).value = 'EMBEDDING';
    setValue(el.querySelector<HTMLInputElement>('#mf-q') as HTMLInputElement, ' emb ');
    el.querySelector('form[role=search]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(MODELS);
    expect(req.request.params.get('status')).toBe('ACTIVE');
    expect(req.request.params.get('purpose')).toBe('EMBEDDING');
    expect(req.request.params.get('q')).toBe('emb');
    expect(req.request.params.get('page')).toBe('0');
    req.flush(makePage([]));
    await settle();
    expect(buttonByText(el, 'Clear filters')).toBeDefined();
  });

  it('does not create an embedding model without a vector size', async () => {
    const { http, el, settle } = await loaded([]);
    (el.querySelector('#mc-provider') as HTMLSelectElement).value = 'p1';
    (el.querySelector('#mc-provider') as HTMLSelectElement).dispatchEvent(new Event('change'));
    setValue(el.querySelector<HTMLInputElement>('#mc-code') as HTMLInputElement, 'embed-1');
    setValue(el.querySelector<HTMLInputElement>('#mc-name') as HTMLInputElement, 'Embed One');
    const emb = el.querySelector<HTMLInputElement>('input[formcontrolname=supportsEmbedding]') as HTMLInputElement;
    emb.click();
    await settle();
    buttonByText(el, 'Add model')?.click();
    await settle();
    http.expectNone((r) => r.method === 'POST');
    expect(el.textContent).toContain('vector size');
  });

  it('creates a chat model and reloads', async () => {
    const { http, el, settle } = await loaded([]);
    (el.querySelector('#mc-provider') as HTMLSelectElement).value = 'p1';
    (el.querySelector('#mc-provider') as HTMLSelectElement).dispatchEvent(new Event('change'));
    setValue(el.querySelector<HTMLInputElement>('#mc-code') as HTMLInputElement, ' chat-model-1 ');
    setValue(el.querySelector<HTMLInputElement>('#mc-name') as HTMLInputElement, 'Chat Model One');
    buttonByText(el, 'Add model')?.click();
    const req = http.expectOne((r) => r.method === 'POST' && MODELS(r));
    expect(req.request.body).toEqual({
      providerId: 'p1',
      modelCode: 'chat-model-1',
      displayName: 'Chat Model One',
      supportsChat: true,
      supportsEmbedding: false,
      supportsStreaming: false,
      supportsStructuredOutput: false,
    });
    req.flush(makeModel());
    http.expectOne((r) => r.method === 'GET' && MODELS(r)).flush(makePage([makeModel()]));
    await settle();
    expect(el.textContent).toContain('was added');
  });

  it('activates after confirmation using the model version', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Activate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    const req = http.expectOne('/api/v1/platform/models/m1/status');
    expect(req.request.headers.get('If-Match')).toBe('"1"');
    expect(req.request.body).toEqual({ status: 'ACTIVE' });
    req.flush(makeModel({ status: 'ACTIVE', version: 2 }));
    await settle();
    expect(el.textContent).toContain('is now active');
    expect(buttonByText(el, 'Disable')).toBeDefined();
  });

  it('saves a price estimate and requires the "as of" date', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Edit price estimate')?.click();
    await settle();
    setValue(el.querySelector<HTMLInputElement>('#pr-in-m1') as HTMLInputElement, '1.5');
    setValue(el.querySelector<HTMLInputElement>('#pr-out-m1') as HTMLInputElement, '6');
    buttonByText(el, 'Save estimate')?.click();
    await settle();
    http.expectNone((r) => r.method === 'PUT');
    expect(el.textContent).toContain('as of');

    setValue(el.querySelector<HTMLInputElement>('#pr-asof-m1') as HTMLInputElement, '2026-12-01');
    buttonByText(el, 'Save estimate')?.click();
    const req = http.expectOne('/api/v1/platform/models/m1/price');
    expect(req.request.body).toEqual({ inputPricePerMillion: 1.5, outputPricePerMillion: 6, currency: 'USD', asOf: '2026-12-01' });
    req.flush(makeModel({ inputPricePerMillion: 1.5, outputPricePerMillion: 6, priceCurrency: 'USD', priceAsOf: '2026-12-01', version: 2 }));
    await settle();
    expect(el.textContent).toContain('Estimated price saved');
    expect(el.textContent).toContain('USD');
  });

  it('reloads after a version conflict', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Activate')?.click();
    await settle();
    buttonByText(el, 'Confirm')?.click();
    http.expectOne('/api/v1/platform/models/m1/status').flush(apiError('MODEL_VERSION_CONFLICT', 'stale'), { status: 409, statusText: 'Conflict' });
    http.expectOne(MODELS).flush(makePage([makeModel({ version: 5 })]));
    await settle();
    expect(el.textContent).toContain('Someone else changed this model');
  });
  it('tests the connection and says what happened, without showing any reply text', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Test connection')?.click();
    const req = http.expectOne('/api/v1/platform/models/m1/test-connection');
    expect(req.request.method).toBe('POST');
    req.flush({ ok: true, errorCode: null, latencyMs: 420, inputTokens: 7, outputTokens: 2, providerCode: 'NVIDIA', modelCode: 'chat-model-1' });
    await settle();
    expect(el.textContent).toContain('Connection works');
    expect(el.textContent).toContain('420 ms');
  });

  it('explains a failed connection test in plain words', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Test connection')?.click();
    http.expectOne('/api/v1/platform/models/m1/test-connection').flush({ ok: false, errorCode: 'AUTH_FAILED', latencyMs: 90, inputTokens: null, outputTokens: null, providerCode: 'NVIDIA', modelCode: 'chat-model-1' });
    await settle();
    expect(el.textContent).toContain('AUTH_FAILED');
    expect(el.textContent).toContain('rejected the key');
  });

  it('shows the server refusal when the test cannot run, for example no secret reference', async () => {
    const { http, el, settle } = await loaded();
    buttonByText(el, 'Test connection')?.click();
    http.expectOne('/api/v1/platform/models/m1/test-connection').flush(apiError('PROVIDER_SECRET_MISSING', 'x'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('Set a secret reference');
  });

  it('offers no connection test for embedding-only models or without the manage permission', async () => {
    const a = await loaded([makeModel({ supportsChat: false, supportsEmbedding: true, embeddingDimensions: 768 })]);
    expect(buttonByText(a.el, 'Test connection')).toBeUndefined();
    TestBed.resetTestingModule();
    const b = await loaded([makeModel()], ['PLATFORM_MODEL_READ']);
    expect(buttonByText(b.el, 'Test connection')).toBeUndefined();
  });
});
