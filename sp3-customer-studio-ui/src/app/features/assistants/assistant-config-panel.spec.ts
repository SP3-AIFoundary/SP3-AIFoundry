import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage, setValue } from '../../../testing/helpers';
import { makeKb } from '../knowledge/knowledge.testing';
import { AssistantConfigPanel } from './assistant-config-panel';
import { AssistantDetail } from './assistant.models';
import { makeDetail, makeSummary, makeVersion } from './assistant.testing';

async function setup(detail: AssistantDetail = makeDetail(), editable = true) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const fixture: ComponentFixture<AssistantConfigPanel> = TestBed.createComponent(AssistantConfigPanel);
  fixture.componentRef.setInput('detail', detail);
  fixture.componentRef.setInput('editable', editable);
  const http = TestBed.inject(HttpTestingController);
  const saved: AssistantDetail[] = [];
  const dirty: boolean[] = [];
  fixture.componentInstance.saved.subscribe((d) => saved.push(d));
  fixture.componentInstance.dirtyChange.subscribe((d) => dirty.push(d));
  fixture.detectChanges();
  http
    .expectOne((r) => r.url === '/api/v1/knowledge-bases')
    .flush(makePage([makeKb({ knowledgeBaseId: 'kb-1', name: 'Product handbook' }), makeKb({ knowledgeBaseId: 'kb-2', name: 'Policies' })]));
  http.expectOne((r) => r.url === '/api/v1/models').flush([{ modelId: 'm-1', provider: 'OPENAI', displayName: 'Chat One', maxOutputTokens: null }]);
  await settle(fixture);
  return { fixture, http, el: fixture.nativeElement as HTMLElement, saved, dirty };
}

async function settle(f: ComponentFixture<unknown>): Promise<void> {
  f.detectChanges();
  await f.whenStable();
  f.detectChanges();
}

describe('AssistantConfigPanel', () => {
  it('fills the form from the live version when there is no draft', async () => {
    const { el } = await setup();
    expect(el.querySelector<HTMLInputElement>('#a-name')!.value).toBe('HR helper');
    expect(el.querySelector<HTMLTextAreaElement>('#a-instr')!.value).toBe('Answer politely.');
    expect(el.querySelector<HTMLSelectElement>('#a-model')!.value).toBe('m-1');
    expect(el.querySelector<HTMLInputElement>('#a-limit')!.value).toBe('8');
    expect(el.querySelector<HTMLInputElement>('#a-temp')!.value).toBe('0.5');
    const checked = Array.from(el.querySelectorAll<HTMLInputElement>('fieldset input[type="checkbox"]')).map((c) => c.checked);
    expect(checked).toEqual([true, false]);
    expect(el.textContent).toContain('There is no draft yet');
  });

  it('keeps Save disabled until something changes', async () => {
    const { fixture, el, dirty } = await setup();
    expect(buttonByText(el, 'Save draft')!.disabled).toBe(true);
    setValue(el.querySelector<HTMLTextAreaElement>('#a-instr')!, 'Be brief.');
    await settle(fixture);
    expect(buttonByText(el, 'Save draft')!.disabled).toBe(false);
    expect(el.textContent).toContain('unsaved changes');
    expect(dirty.at(-1)).toBe(true);
    buttonByText(el, 'Discard changes')!.click();
    await settle(fixture);
    expect(el.querySelector<HTMLTextAreaElement>('#a-instr')!.value).toBe('Answer politely.');
    expect(dirty.at(-1)).toBe(false);
  });

  it('saves the whole draft with If-Match and reports the result', async () => {
    const { fixture, http, el, saved } = await setup();
    setValue(el.querySelector<HTMLTextAreaElement>('#a-instr')!, 'Be brief.');
    setValue(el.querySelector<HTMLInputElement>('#a-min')!, '0.3');
    const second = el.querySelectorAll<HTMLInputElement>('fieldset input[type="checkbox"]')[1];
    second.checked = true;
    second.dispatchEvent(new Event('change'));
    await settle(fixture);
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    const req = http.expectOne('/api/v1/assistants/as-1');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toMatchObject({
      name: 'HR helper',
      instructions: 'Be brief.',
      modelId: 'm-1',
      minSimilarity: 0.3,
      retrievalLimit: 8,
      knowledgeBaseIds: ['kb-1', 'kb-2'],
    });
    const result = makeDetail({ summary: makeSummary({ version: 4, hasDraft: true }), draft: makeVersion({ state: 'DRAFT', versionNumber: 2, instructions: 'Be brief.' }) });
    req.flush(result);
    await settle(fixture);
    expect(saved).toHaveLength(1);
  });

  it('does not send an invalid form and says what is wrong', async () => {
    const { fixture, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#a-limit')!, '50');
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    await settle(fixture);
    http.expectNone('/api/v1/assistants/as-1');
    expect(el.querySelector('#a-limit-err')?.textContent).toContain('1 to 20');
    expect(el.querySelector('#a-limit')?.getAttribute('aria-invalid')).toBe('true');
  });

  it('shows the server message for a field next to that field', async () => {
    const { fixture, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#a-name')!, 'Taken');
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    http
      .expectOne('/api/v1/assistants/as-1')
      .flush(apiError('VALIDATION_FAILED', 'x', [{ field: 'name', message: 'Contains a control character.' }]), { status: 400, statusText: 'Bad Request' });
    await settle(fixture);
    expect(el.querySelector('#a-name-err')?.textContent).toContain('Contains a control character.');
  });

  it('shows a stale-data conflict in words', async () => {
    const { fixture, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#a-name')!, 'Renamed');
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    http.expectOne('/api/v1/assistants/as-1').flush(apiError('ASSISTANT_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(fixture);
    expect(el.textContent).toContain('Changed by someone else');
  });

  it('keeps an archived knowledge base visible so it can be removed', async () => {
    const detail = makeDetail({
      published: makeVersion({ knowledgeBases: [{ knowledgeBaseId: 'kb-9', name: 'Old', status: 'ARCHIVED' }] }),
    });
    const { el } = await setup(detail);
    expect(el.textContent).toContain('Old');
    expect(el.textContent).toContain('archived');
  });

  it('keeps a model that is not available listed, with a warning label', async () => {
    const detail = makeDetail({
      published: makeVersion({ model: { modelId: 'm-9', displayName: 'Retired', providerCode: 'OPENAI', available: false } }),
    });
    const { el } = await setup(detail);
    expect(el.querySelector<HTMLSelectElement>('#a-model')!.textContent).toContain('Retired (not available)');
  });

  it('is read-only for an archived assistant', async () => {
    const { el } = await setup(makeDetail(), false);
    expect(el.querySelector<HTMLInputElement>('#a-name')!.disabled).toBe(true);
    expect(buttonByText(el, 'Save draft')).toBeUndefined();
  });
});
