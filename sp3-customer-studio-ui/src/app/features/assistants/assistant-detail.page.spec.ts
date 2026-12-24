import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, installDialogPolyfill, makePage, makeSessionUser } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { makeKb } from '../knowledge/knowledge.testing';
import { AssistantDetailPage } from './assistant-detail.page';
import { AssistantDetail } from './assistant.models';
import { makeDetail, makeSummary, makeVersion } from './assistant.testing';

const URL = '/api/v1/assistants/as-1';

async function setup(detail: AssistantDetail = makeDetail()) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'assistants/:id', component: AssistantDetailPage }], withComponentInputBinding()), provideHttpClient(), provideHttpClientTesting()],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions: ['TENANT_ASSISTANT_MANAGE'] }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/assistants/as-1', AssistantDetailPage);
  harness.detectChanges();
  http.expectOne(URL).flush(detail);
  harness.detectChanges();
  // the configuration panel reads the knowledge bases and chat models
  http.expectOne((r) => r.url === '/api/v1/knowledge-bases').flush(makePage([makeKb({ knowledgeBaseId: 'kb-1' })]));
  http.expectOne((r) => r.url === '/api/v1/models').flush([{ modelId: 'm-1', provider: 'OPENAI', displayName: 'Chat One', maxOutputTokens: null }]);
  await settle(harness);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

const dialogSubmit = (el: HTMLElement) => el.querySelector<HTMLButtonElement>('dialog button[type="submit"]');

describe('AssistantDetailPage', () => {
  it('shows the assistant with its status as text and the four sections', async () => {
    const { el } = await setup();
    expect(el.querySelector('h1')?.textContent).toContain('HR helper');
    expect(el.querySelector('.badge')?.textContent?.trim()).toBe('Published');
    const tabs = Array.from(el.querySelectorAll('[role="tab"]')).map((t) => t.textContent?.trim());
    expect(tabs).toEqual(['Configuration', 'Access', 'Versions', 'Try a question']);
    expect(el.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toContain('Configuration');
    expect(el.querySelector('app-assistant-config-panel')).not.toBeNull();
    // other panels are created when first opened
    expect(el.querySelector('app-assistant-access-panel')).toBeNull();
  });

  it('cannot publish while there is no draft, and says why', async () => {
    const { el } = await setup();
    expect(buttonByText(el, 'Publish')!.disabled).toBe(true);
    expect(el.textContent).toContain('nothing to publish');
  });

  it('lists what still blocks publishing instead of offering the button', async () => {
    const { harness, el } = await setup(
      makeDetail({
        summary: makeSummary({ status: 'DRAFT', currentVersionNumber: null, hasDraft: true }),
        published: null,
        draft: makeVersion({ state: 'DRAFT', versionNumber: 1, instructions: '', model: null, knowledgeBases: [] }),
        draftIssues: [
          { code: 'INSTRUCTIONS_REQUIRED', field: 'instructions', message: 'Write the instructions.' },
          { code: 'MODEL_REQUIRED', field: 'modelId', message: 'Choose the chat model.' },
        ],
      }),
    );
    buttonByText(el, 'Publish')!.click();
    await settle(harness);
    const dialog = el.querySelector('dialog')!;
    expect(dialog.textContent).toContain('Write the instructions.');
    expect(dialog.textContent).toContain('Choose the chat model.');
    expect(dialogSubmit(el)).toBeNull();
  });

  it('publishes after confirmation with the current version as If-Match', async () => {
    const draft = makeVersion({ state: 'DRAFT', versionNumber: 2 });
    const { harness, http, el } = await setup(makeDetail({ summary: makeSummary({ hasDraft: true }), draft }));
    buttonByText(el, 'Publish')!.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.textContent).toContain('version 2');
    dialogSubmit(el)!.click();
    const req = http.expectOne(`${URL}/publish`);
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    req.flush(makeDetail({ summary: makeSummary({ currentVersionNumber: 2, version: 4 }), published: makeVersion({ versionNumber: 2 }) }));
    await settle(harness);
    expect(el.textContent).toContain('Live version 2.');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);
  });

  it('shows the blockers the server reports when publishing is refused', async () => {
    const draft = makeVersion({ state: 'DRAFT', versionNumber: 2 });
    const { harness, http, el } = await setup(makeDetail({ summary: makeSummary({ hasDraft: true }), draft }));
    buttonByText(el, 'Publish')!.click();
    await settle(harness);
    dialogSubmit(el)!.click();
    http
      .expectOne(`${URL}/publish`)
      .flush(apiError('ASSISTANT_NOT_READY', 'x', [{ field: 'knowledgeBaseIds', message: 'The knowledge base "Old" is archived.' }]), {
        status: 409,
        statusText: 'Conflict',
      });
    await settle(harness);
    const dialog = el.querySelector('dialog')!;
    expect(dialog.textContent).toContain('Not ready to publish');
    expect(dialog.textContent).toContain('The knowledge base "Old" is archived.');
    expect(dialog.hasAttribute('open')).toBe(true);
  });

  it('offers a reload after a stale-data conflict', async () => {
    const draft = makeVersion({ state: 'DRAFT', versionNumber: 2 });
    const { harness, http, el } = await setup(makeDetail({ summary: makeSummary({ hasDraft: true }), draft }));
    buttonByText(el, 'Archive')!.click();
    await settle(harness);
    dialogSubmit(el)!.click();
    http.expectOne(`${URL}/archive`).flush(apiError('ASSISTANT_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('dialog')?.textContent).toContain('Changed by someone else');
    expect(buttonByText(el, 'Reload assistant')).toBeDefined();
  });

  it('shows what is wrong with the live version', async () => {
    const { el } = await setup(
      makeDetail({
        summary: makeSummary({ needsAttention: true }),
        publishedIssues: [{ code: 'KB_ARCHIVED', field: 'knowledgeBaseIds', message: 'The knowledge base "Old" is archived.' }],
      }),
    );
    expect(el.textContent).toContain('The live version needs attention');
    expect(el.textContent).toContain('The knowledge base "Old" is archived.');
    expect(Array.from(el.querySelectorAll('.badge')).map((b) => b.textContent?.trim())).toContain('Needs attention');
  });

  it('shows an archived assistant as read-only with only Restore', async () => {
    const { el } = await setup(makeDetail({ summary: makeSummary({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z' }) }));
    expect(el.textContent).toContain('This assistant is archived');
    expect(buttonByText(el, 'Restore')).toBeDefined();
    expect(buttonByText(el, 'Publish')).toBeUndefined();
    expect(buttonByText(el, 'Save draft')).toBeUndefined();
  });

  it('opens the other sections when asked, keeping the first one', async () => {
    const { harness, http, el } = await setup();
    el.querySelector<HTMLButtonElement>('#tab-versions')!.click();
    harness.detectChanges();
    http.expectOne(`${URL}/versions`).flush([{ versionId: 'v-1', versionNumber: 1, state: 'PUBLISHED', createdAt: '2026-12-01T10:00:00Z', publishedAt: '2026-12-02T10:00:00Z' }]);
    await settle(harness);
    expect(el.querySelector('#panel-versions')?.hasAttribute('hidden')).toBe(false);
    expect(el.querySelector('#panel-config')?.hasAttribute('hidden')).toBe(true);
    expect(el.querySelector('app-assistant-config-panel')).not.toBeNull();
  });
});
