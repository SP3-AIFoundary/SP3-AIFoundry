import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, setValue } from '../../../testing/helpers';
import { NoticeService } from '../../shared/notice.service';
import { KbFormPage } from './kb-form.page';
import { makeKb } from './knowledge.testing';

@Component({ template: '' })
class Stub {}

async function setup(url: string) {
  TestBed.configureTestingModule({
    providers: [
      provideRouter(
        [
          { path: 'knowledge-bases/new', component: KbFormPage },
          { path: 'knowledge-bases/:id/edit', component: KbFormPage },
          { path: 'knowledge-bases/:id', component: Stub },
          { path: 'knowledge-bases', component: Stub },
        ],
        withComponentInputBinding(),
      ),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, KbFormPage);
  harness.detectChanges();
  const el = harness.routeNativeElement as HTMLElement;
  const q = <T extends HTMLElement>(sel: string) => el.querySelector<T>(sel) as T;
  return { harness, http, el, q };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

const submit = (q: <T extends HTMLElement>(s: string) => T) => q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
const KB_URL = '/api/v1/knowledge-bases';

describe('KbFormPage: create', () => {
  it('blocks an empty submit and sends nothing', async () => {
    const { harness, http, el, q } = await setup('/knowledge-bases/new');
    expect(el.querySelector('h1')?.textContent).toContain('Create knowledge base');
    submit(q);
    await settle(harness);
    http.expectNone(KB_URL);
    expect(el.querySelector('#k-name-err')?.textContent).toContain('required');
    expect(q<HTMLInputElement>('#k-name').getAttribute('aria-invalid')).toBe('true');
  });

  it('refuses a name made only of spaces or containing control characters', async () => {
    const { harness, http, el, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), '    ');
    submit(q);
    await settle(harness);
    expect(el.querySelector('#k-name-err')?.textContent).toContain('must not be blank');

    setValue(q<HTMLInputElement>('#k-name'), 'bad\tname');
    await settle(harness);
    expect(el.querySelector('#k-name-err')?.textContent).toContain('control characters');
    http.expectNone(KB_URL);
  });

  it('creates with trimmed text, shows a notice and opens the new knowledge base', async () => {
    const { harness, http, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), '  Product handbook ');
    setValue(q<HTMLTextAreaElement>('#k-desc'), ' About the product ');
    submit(q);
    await settle(harness);
    const req = http.expectOne(KB_URL);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ name: 'Product handbook', description: 'About the product' });
    req.flush(makeKb({ knowledgeBaseId: 'kb-9', name: 'Product handbook' }));
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/knowledge-bases/kb-9');
    expect(TestBed.inject(NoticeService).current()?.text).toContain('Product handbook');
  });

  it('leaves the description out when it is empty', async () => {
    const { harness, http, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), 'Only a name');
    submit(q);
    await settle(harness);
    const req = http.expectOne(KB_URL);
    expect(req.request.body).toEqual({ name: 'Only a name' });
    req.flush(makeKb());
  });

  it('shows a taken name on the name field and lets the user fix it', async () => {
    const { harness, http, el, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), 'Taken');
    submit(q);
    await settle(harness);
    http.expectOne(KB_URL).flush(apiError('KB_NAME_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('#k-name-err')?.textContent).toContain('already exists');
    expect(el.querySelector('.banner')).toBeNull();
    expect(q<HTMLButtonElement>('button[type="submit"]').disabled).toBe(false);

    setValue(q<HTMLInputElement>('#k-name'), 'Taken 2');
    await settle(harness);
    expect(el.querySelector('#k-name-err')).toBeNull();
  });

  it('maps server validation details onto the fields', async () => {
    const { harness, http, el, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), 'Fine');
    submit(q);
    await settle(harness);
    http
      .expectOne(KB_URL)
      .flush(apiError('VALIDATION_FAILED', 'bad', [{ field: 'description', message: 'Server says no.' }]), { status: 400, statusText: 'Bad Request' });
    await settle(harness);
    expect(el.querySelector('#k-desc-err')?.textContent).toContain('Server says no.');
  });

  it('shows a banner with the reference when the account is not active', async () => {
    const { harness, http, el, q } = await setup('/knowledge-bases/new');
    setValue(q<HTMLInputElement>('#k-name'), 'Fine');
    submit(q);
    await settle(harness);
    http.expectOne(KB_URL).flush(apiError('TENANT_NOT_ACTIVE'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('account is active');
    expect(el.querySelector('.banner')?.textContent).toContain('trace-123');
  });
});

describe('KbFormPage: edit', () => {
  async function editSetup(kb = makeKb()) {
    const ctx = await setup('/knowledge-bases/kb-1/edit');
    ctx.http.expectOne(`${KB_URL}/kb-1`).flush(kb);
    await settle(ctx.harness);
    return ctx;
  }

  it('loads the knowledge base into the form', async () => {
    const { el, q } = await editSetup();
    expect(el.querySelector('h1')?.textContent).toContain('Edit knowledge base');
    expect(q<HTMLInputElement>('#k-name').value).toBe('Product handbook');
    expect(q<HTMLTextAreaElement>('#k-desc').value).toBe('Everything about the product.');
  });

  it('saves with the version as If-Match and returns to the detail page', async () => {
    const { harness, http, q } = await editSetup(makeKb({ version: 3 }));
    setValue(q<HTMLInputElement>('#k-name'), 'Renamed');
    setValue(q<HTMLTextAreaElement>('#k-desc'), '');
    submit(q);
    await settle(harness);
    const req = http.expectOne(`${KB_URL}/kb-1`);
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({ name: 'Renamed', description: '' });
    req.flush(makeKb({ name: 'Renamed', description: null, version: 4 }));
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/knowledge-bases/kb-1');
    expect(TestBed.inject(NoticeService).current()?.text).toContain('saved');
  });

  it('after a stale-version conflict offers to reload the latest version', async () => {
    const { harness, http, el, q } = await editSetup();
    setValue(q<HTMLInputElement>('#k-name'), 'My edit');
    submit(q);
    await settle(harness);
    http.expectOne(`${KB_URL}/kb-1`).flush(apiError('KB_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('changed by someone else');

    buttonByText(el, 'Reload latest version')?.click();
    await settle(harness);
    http.expectOne(`${KB_URL}/kb-1`).flush(makeKb({ name: 'Their edit', version: 1 }));
    await settle(harness);
    expect(q<HTMLInputElement>('#k-name').value).toBe('Their edit');
    expect(el.querySelector('.banner')).toBeNull();
  });

  it('does not offer a form for an archived knowledge base', async () => {
    const { el } = await editSetup(makeKb({ status: 'ARCHIVED', archivedAt: '2026-12-03T10:00:00Z' }));
    expect(el.textContent).toContain('This knowledge base is archived');
    expect(el.querySelector('form')).toBeNull();
  });

  it('shows not-found without a retry button', async () => {
    const { harness, http, el } = await setup('/knowledge-bases/kb-1/edit');
    http.expectOne(`${KB_URL}/kb-1`).flush(apiError('KB_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    expect(el.textContent).toContain('Knowledge base not found');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('shows an error with a retry for server problems', async () => {
    const { harness, http, el } = await setup('/knowledge-bases/kb-1/edit');
    http.expectOne(`${KB_URL}/kb-1`).flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    expect(el.textContent).toContain('Something went wrong');
    buttonByText(el, 'Try again')?.click();
    await settle(harness);
    http.expectOne(`${KB_URL}/kb-1`).flush(makeKb());
    await settle(harness);
    expect(el.querySelector('form')).not.toBeNull();
  });
});
