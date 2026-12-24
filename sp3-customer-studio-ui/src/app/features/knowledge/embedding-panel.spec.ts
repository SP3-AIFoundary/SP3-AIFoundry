import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { apiError, buttonByText, installDialogPolyfill, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { EmbeddingPanel } from './embedding-panel';
import { EmbeddingModelOption, EmbeddingStatus } from './knowledge.models';

const STATUS = '/api/v1/knowledge-bases/kb-1/embedding';
const MODELS = (r: { url: string; params: { get(name: string): string | null } }) => r.url === '/api/v1/models' && r.params.get('purpose') === 'EMBEDDING';

function makeStatus(overrides: Partial<EmbeddingStatus> = {}): EmbeddingStatus {
  return {
    embeddingModel: null,
    modelChosen: false,
    modelUnavailable: false,
    documentsIndexed: 0,
    documentsWaiting: 0,
    documentsProcessing: 0,
    documentsFailed: 0,
    version: 3,
    ...overrides,
  };
}

const CHOSEN = { modelId: 'm-1', displayName: 'Embed One', providerCode: 'NVIDIA', dimensions: 1024 };

const OPTIONS: EmbeddingModelOption[] = [
  { modelId: 'm-1', provider: 'NVIDIA', displayName: 'Embed One', embeddingDimensions: 1024 },
  { modelId: 'm-2', provider: 'OPENAI', displayName: 'Embed Two', embeddingDimensions: 1024 },
  { modelId: 'm-3', provider: 'OPENAI', displayName: 'Too Small', embeddingDimensions: 768 },
];

async function settle(f: ComponentFixture<EmbeddingPanel>): Promise<void> {
  f.detectChanges();
  await f.whenStable();
  f.detectChanges();
}

async function setup(status: EmbeddingStatus = makeStatus(), opts: { permissions?: string[]; kbActive?: boolean; models?: EmbeddingModelOption[]; modelsError?: boolean } = {}) {
  installDialogPolyfill();
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const permissions = opts.permissions ?? ['TENANT_KB_READ', 'TENANT_KB_MANAGE', 'TENANT_MODEL_READ'];
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const fixture = TestBed.createComponent(EmbeddingPanel);
  fixture.componentRef.setInput('kbId', 'kb-1');
  fixture.componentRef.setInput('kbActive', opts.kbActive ?? true);
  const indexing: boolean[] = [];
  const versions: number[] = [];
  fixture.componentInstance.indexing.subscribe((v) => indexing.push(v));
  fixture.componentInstance.versionChange.subscribe((v) => versions.push(v));
  const http = TestBed.inject(HttpTestingController);
  await settle(fixture);
  http.expectOne(STATUS).flush(status);
  if (permissions.includes('TENANT_KB_MANAGE') && permissions.includes('TENANT_MODEL_READ') && (opts.kbActive ?? true)) {
    if (opts.modelsError) {
      http.expectOne(MODELS).flush(apiError('INTERNAL', 'boom'), { status: 500, statusText: 'Server Error' });
    } else {
      http.expectOne(MODELS).flush(opts.models ?? OPTIONS);
    }
  }
  await settle(fixture);
  return { fixture, http, el: fixture.nativeElement as HTMLElement, indexing, versions };
}

function pick(el: HTMLElement, selector: string, value: string): void {
  const select = el.querySelector<HTMLSelectElement>(selector);
  if (!select) throw new Error('no select ' + selector);
  select.value = value;
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('EmbeddingPanel', () => {
  it('says that no model is chosen and offers only models of the supported size', async () => {
    const { el } = await setup();
    expect(el.textContent).toContain('No embedding model is chosen yet');
    const options = Array.from(el.querySelectorAll('#emb-model option')).map((o) => o.textContent?.trim());
    expect(options).toEqual(['Select a model…', 'Embed One (NVIDIA)', 'Embed Two (OPENAI)']);
    expect(buttonByText(el, 'Save model')?.disabled).toBe(true);
    expect(buttonByText(el, 'Re-index…')).toBeUndefined();
  });

  it('saves the chosen model with the knowledge base version as If-Match and shows the result', async () => {
    const { fixture, http, el, versions, indexing } = await setup(makeStatus({ documentsWaiting: 2 }));
    pick(el, '#emb-model', 'm-2');
    await settle(fixture);
    const save = buttonByText(el, 'Save model');
    expect(save?.disabled).toBe(false);
    save?.click();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1/embedding-model');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({ modelId: 'm-2' });
    req.flush(makeStatus({ modelChosen: true, embeddingModel: { ...CHOSEN, modelId: 'm-2', displayName: 'Embed Two', providerCode: 'OPENAI' }, documentsWaiting: 2, version: 4 }));
    await settle(fixture);
    expect(el.textContent).toContain('Embed Two (OPENAI, 1024 dimensions)');
    expect(versions).toEqual([4]);
    expect(indexing).toContain(true);
    http.expectNone(STATUS); // the next status check is timer-driven, not immediate
  });

  it('tells the user when the model is locked and offers a reload', async () => {
    const { fixture, http, el } = await setup();
    pick(el, '#emb-model', 'm-1');
    await settle(fixture);
    buttonByText(el, 'Save model')?.click();
    http.expectOne('/api/v1/knowledge-bases/kb-1/embedding-model').flush(apiError('EMBEDDING_MODEL_LOCKED'), { status: 409, statusText: 'Conflict' });
    await settle(fixture);
    expect(el.querySelector('.banner')?.textContent).toContain('Model is locked');
    expect(buttonByText(el, 'Reload')).toBeDefined();
  });

  it('shows the counts as text and, with indexed documents, no chooser but a re-index action', async () => {
    const { el } = await setup(makeStatus({ modelChosen: true, embeddingModel: CHOSEN, documentsIndexed: 5, documentsFailed: 1 }));
    expect(el.textContent).toContain('Embed One (NVIDIA, 1024 dimensions)');
    expect(el.querySelector('#emb-model')).toBeNull();
    expect(buttonByText(el, 'Re-index…')).toBeDefined();
    const text = el.querySelector('dl')?.textContent ?? '';
    expect(text).toContain('Indexed');
    expect(text).toContain('5');
    expect(text).toContain('Failed');
  });

  it('re-indexes after a confirmation, keeping the model when it was not changed', async () => {
    const { fixture, http, el, versions } = await setup(makeStatus({ modelChosen: true, embeddingModel: CHOSEN, documentsIndexed: 2 }));
    buttonByText(el, 'Re-index…')?.click();
    await settle(fixture);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    el.querySelector<HTMLButtonElement>('dialog button[type="submit"]')?.click();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1/reindex');
    expect(req.request.method).toBe('POST');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({});
    req.flush(makeStatus({ modelChosen: true, embeddingModel: CHOSEN, documentsWaiting: 2, version: 4 }));
    await settle(fixture);
    expect(versions).toEqual([4]);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
  });

  it('re-indexes with another model when one is picked in the dialog', async () => {
    const { fixture, http, el } = await setup(makeStatus({ modelChosen: true, embeddingModel: CHOSEN, documentsIndexed: 2 }));
    buttonByText(el, 'Re-index…')?.click();
    await settle(fixture);
    pick(el, '#reindex-model', 'm-2');
    el.querySelector<HTMLButtonElement>('dialog button[type="submit"]')?.click();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1/reindex');
    expect(req.request.body).toEqual({ modelId: 'm-2' });
    req.flush(makeStatus({ modelChosen: true, embeddingModel: { ...CHOSEN, modelId: 'm-2' }, version: 4 }));
  });

  it('read-only users see the state but no controls and no model list is requested', async () => {
    const { el, http } = await setup(makeStatus({ modelChosen: true, embeddingModel: CHOSEN, documentsIndexed: 1 }), { permissions: ['TENANT_KB_READ'] });
    expect(el.textContent).toContain('Embed One');
    expect(buttonByText(el, 'Re-index…')).toBeUndefined();
    expect(el.querySelector('#emb-model')).toBeNull();
    http.expectNone(MODELS);
  });

  it('warns when the chosen model is no longer available', async () => {
    const { el } = await setup(makeStatus({ modelChosen: true, modelUnavailable: true, embeddingModel: null, documentsWaiting: 3 }));
    expect(el.textContent).toContain('not available any more');
  });

  it('explains when no suitable model is enabled', async () => {
    const { el } = await setup(makeStatus(), { models: [OPTIONS[2]] });
    expect(el.textContent).toContain('No embedding model with 1024 dimensions is enabled');
    expect(el.textContent).toContain('Too Small (768)');
  });

  it('says that the models could not be loaded instead of claiming that none is enabled', async () => {
    const { el } = await setup(makeStatus(), { modelsError: true });
    expect(el.textContent).toContain('could not be loaded');
    expect(el.textContent).not.toContain('No embedding model with 1024 dimensions is enabled');
  });

  it('offers nothing to change on an archived knowledge base', async () => {
    const { el } = await setup(makeStatus({ modelChosen: true, embeddingModel: CHOSEN }), { kbActive: false });
    expect(el.querySelector('#emb-model')).toBeNull();
    expect(buttonByText(el, 'Re-index…')).toBeUndefined();
  });

  it('shows a problem with a retry when the status cannot be loaded', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(SessionService).user.set(makeSessionUser({ permissions: ['TENANT_KB_READ'] }));
    const fixture = TestBed.createComponent(EmbeddingPanel);
    fixture.componentRef.setInput('kbId', 'kb-1');
    const http = TestBed.inject(HttpTestingController);
    await settle(fixture);
    http.expectOne(STATUS).flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(fixture);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    buttonByText(el, 'Try again')?.click();
    http.expectOne(STATUS).flush(makeStatus());
  });
});
