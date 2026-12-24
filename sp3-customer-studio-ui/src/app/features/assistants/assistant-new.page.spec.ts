import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, setValue } from '../../../testing/helpers';
import { AssistantNewPage } from './assistant-new.page';
import { makeDetail } from './assistant.testing';

async function setup() {
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'assistants/new', component: AssistantNewPage }, { path: 'assistants/:id', children: [] }]), provideHttpClient(), provideHttpClientTesting()],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/assistants/new', AssistantNewPage);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

describe('AssistantNewPage', () => {
  it('asks for a name before sending anything', async () => {
    const { harness, http, el } = await setup();
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    await settle(harness);
    expect(el.textContent).toContain('Enter a name.');
    http.expectNone('/api/v1/assistants');
  });

  it('creates the assistant and opens its editor', async () => {
    const { harness, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#a-name')!, '  HR helper ');
    setValue(el.querySelector<HTMLTextAreaElement>('#a-desc')!, 'About HR');
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    const req = http.expectOne('/api/v1/assistants');
    expect(req.request.body).toEqual({ name: 'HR helper', description: 'About HR' });
    req.flush(makeDetail(), { status: 201, statusText: 'Created' });
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/assistants/as-1');
  });

  it('explains a name that is already used', async () => {
    const { harness, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#a-name')!, 'HR helper');
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    http.expectOne('/api/v1/assistants').flush(apiError('ASSISTANT_NAME_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.textContent).toContain('Name already used');
    expect(el.textContent).toContain('trace-123');
  });
});
