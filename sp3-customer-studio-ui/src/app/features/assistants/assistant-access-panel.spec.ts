import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage } from '../../../testing/helpers';
import { AssistantAccessPanel } from './assistant-access-panel';
import { AssistantAccess } from './assistant.models';

const URL = '/api/v1/assistants/as-1/access';
const ROLES = [
  { roleId: 'r-1', code: 'TENANT_ADMIN', name: 'Administrator', description: '' },
  { roleId: 'r-2', code: 'TENANT_MEMBER', name: 'Member', description: '' },
];
const DEPARTMENTS = [{ departmentId: 'd-1', name: 'Finance', description: null, memberCount: 2, createdAt: '', updatedAt: '', version: 0 }];

const open: AssistantAccess = { assistantId: 'as-1', mode: 'ALL', principals: [], version: 3 };

async function setup(access: AssistantAccess = open) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const fixture: ComponentFixture<AssistantAccessPanel> = TestBed.createComponent(AssistantAccessPanel);
  fixture.componentRef.setInput('assistantId', 'as-1');
  fixture.componentRef.setInput('assistantVersion', 3);
  const http = TestBed.inject(HttpTestingController);
  let changed = 0;
  fixture.componentInstance.changed.subscribe(() => changed++);
  fixture.detectChanges();
  http.expectOne(URL).flush(access);
  http.expectOne('/api/v1/assistants/access-options').flush(ROLES);
  http.expectOne((r) => r.url === '/api/v1/departments').flush(makePage(DEPARTMENTS));
  await settle(fixture);
  return { fixture, http, el: fixture.nativeElement as HTMLElement, changed: () => changed };
}

async function settle(f: ComponentFixture<unknown>): Promise<void> {
  f.detectChanges();
  await f.whenStable();
  f.detectChanges();
}

function choose(el: HTMLElement, selector: string, on: boolean): void {
  const box = el.querySelector<HTMLInputElement>(selector)!;
  box.checked = on;
  box.dispatchEvent(new Event('change'));
}

describe('AssistantAccessPanel', () => {
  it('shows an open assistant without a role list', async () => {
    const { el } = await setup();
    expect(el.querySelector<HTMLInputElement>('input[value="ALL"]')!.checked).toBe(true);
    expect(el.querySelector('fieldset legend + label input[type="checkbox"]')).toBeNull();
    expect(buttonByText(el, 'Save access')!.disabled).toBe(true);
  });

  it('refuses a restricted assistant with nobody listed, without calling the server', async () => {
    const { fixture, http, el } = await setup();
    el.querySelector<HTMLInputElement>('input[value="RESTRICTED"]')!.dispatchEvent(new Event('change'));
    await settle(fixture);
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    await settle(fixture);
    http.expectNone(URL);
    expect(el.textContent).toContain('Choose at least one role or department');
  });

  it('saves the chosen roles and departments with If-Match and tells the page', async () => {
    const { fixture, http, el, changed } = await setup();
    el.querySelector<HTMLInputElement>('input[value="RESTRICTED"]')!.dispatchEvent(new Event('change'));
    await settle(fixture);
    const boxes = el.querySelectorAll<HTMLInputElement>('fieldset input[type="checkbox"]');
    expect(boxes).toHaveLength(3);
    choose(el, 'fieldset:nth-of-type(2) input[type="checkbox"]', true);
    boxes[2].checked = true;
    boxes[2].dispatchEvent(new Event('change'));
    await settle(fixture);
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    const req = http.expectOne(URL);
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body.mode).toBe('RESTRICTED');
    expect(req.request.body.principals).toEqual([
      { type: 'ROLE', id: 'r-1' },
      { type: 'DEPARTMENT', id: 'd-1' },
    ]);
    req.flush({ assistantId: 'as-1', mode: 'RESTRICTED', principals: [{ type: 'ROLE', id: 'r-1', name: 'Administrator' }, { type: 'DEPARTMENT', id: 'd-1', name: 'Finance' }], version: 4 });
    await settle(fixture);
    expect(changed()).toBe(1);
  });

  it('sends no principals when switched back to everyone', async () => {
    const { fixture, http, el } = await setup({ ...open, mode: 'RESTRICTED', principals: [{ type: 'ROLE', id: 'r-2', name: 'Member' }] });
    el.querySelector<HTMLInputElement>('input[value="ALL"]')!.dispatchEvent(new Event('change'));
    await settle(fixture);
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    const req = http.expectOne(URL);
    expect(req.request.body).toEqual({ mode: 'ALL', principals: [] });
    req.flush({ ...open, version: 4 });
  });

  it('shows a stale-data conflict in words', async () => {
    const { fixture, http, el } = await setup({ ...open, mode: 'RESTRICTED', principals: [{ type: 'ROLE', id: 'r-2', name: 'Member' }] });
    choose(el, 'fieldset:nth-of-type(2) input[type="checkbox"]', true);
    await settle(fixture);
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    http.expectOne(URL).flush(apiError('ASSISTANT_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(fixture);
    expect(el.textContent).toContain('Changed by someone else');
  });
});
