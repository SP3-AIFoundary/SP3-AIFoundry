import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage } from '../../../testing/helpers';
import { NoticeService } from '../../shared/notice.service';
import { AccessPanel } from './access-panel';
import { DocumentAccess } from './access.models';
import { makeAccess, makeDepartment } from './access.testing';

const ACCESS = '/api/v1/documents/doc-1/access';
const DEPTS = (r: { url: string }) => r.url === '/api/v1/departments';

async function settle(f: ComponentFixture<AccessPanel>): Promise<void> {
  f.detectChanges();
  await f.whenStable();
  f.detectChanges();
}

async function setup(access: DocumentAccess = makeAccess(), opts: { editable?: boolean; departments?: ReturnType<typeof makeDepartment>[] } = {}) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  const fixture = TestBed.createComponent(AccessPanel);
  fixture.componentRef.setInput('documentId', 'doc-1');
  fixture.componentRef.setInput('editable', opts.editable ?? true);
  let changes = 0;
  fixture.componentInstance.changed.subscribe(() => changes++);
  const http = TestBed.inject(HttpTestingController);
  await settle(fixture);
  http.expectOne(ACCESS).flush(access);
  await settle(fixture);
  http.expectOne(DEPTS).flush(makePage(opts.departments ?? [makeDepartment({ departmentId: 'dep-1', name: 'Finance' }), makeDepartment({ departmentId: 'dep-2', name: 'Legal' })]));
  await settle(fixture);
  return { fixture, http, el: fixture.nativeElement as HTMLElement, changes: () => changes };
}

function choose(el: HTMLElement, selector: string, value: string): void {
  const select = el.querySelector<HTMLSelectElement>(selector)!;
  select.value = value;
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('AccessPanel', () => {
  it('shows an open document as visible to everyone, with nothing to save yet', async () => {
    const { el } = await setup();
    expect(el.querySelector<HTMLInputElement>('input[value="TENANT"]')?.checked).toBe(true);
    expect(el.querySelector('table')).toBeNull();
    expect(buttonByText(el, 'Save')?.disabled).toBe(true);
  });

  it('shows the listed people and departments of a restricted document', async () => {
    const { el } = await setup(
      makeAccess({
        mode: 'RESTRICTED',
        principals: [
          { type: 'USER', id: 'u-1', name: 'Ann Accountant', email: 'ann@acme.test' },
          { type: 'DEPARTMENT', id: 'dep-1', name: 'Finance', email: null },
        ],
      }),
    );
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.textContent).toContain('ann@acme.test');
    expect(el.textContent).toContain('Department');
  });

  it('will not save a restricted document that nobody can read', async () => {
    const { fixture, http, el } = await setup();
    el.querySelector<HTMLInputElement>('input[value="RESTRICTED"]')?.click();
    await settle(fixture);
    expect(el.textContent).toContain('Nobody is listed');
    expect(buttonByText(el, 'Save')?.disabled).toBe(true);
    http.expectNone((r) => r.method === 'PUT');
  });

  it('restricts to a department and saves with the document version as If-Match', async () => {
    const { fixture, http, el, changes } = await setup();
    el.querySelector<HTMLInputElement>('input[value="RESTRICTED"]')?.click();
    await settle(fixture);
    choose(el, '#acl-dept', 'dep-2');
    await settle(fixture);
    buttonByText(el, 'Add department')?.click();
    await settle(fixture);
    expect(el.textContent).toContain('Legal');
    expect(el.querySelector('#acl-dept option[value="dep-2"]')).toBeNull();
    buttonByText(el, 'Save')?.click();
    await settle(fixture);
    const req = http.expectOne((r) => r.method === 'PUT' && r.url === ACCESS);
    expect(req.request.headers.get('If-Match')).toBe('"4"');
    expect(req.request.body).toEqual({ mode: 'RESTRICTED', principals: [{ type: 'DEPARTMENT', id: 'dep-2' }] });
    req.flush(makeAccess({ mode: 'RESTRICTED', version: 5, principals: [{ type: 'DEPARTMENT', id: 'dep-2', name: 'Legal', email: null }] }));
    await settle(fixture);
    expect(changes()).toBe(1);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('saved');
    expect(buttonByText(el, 'Save')?.disabled).toBe(true);
  });

  it('opens a restricted document to everyone with an empty list', async () => {
    const { fixture, http, el } = await setup(makeAccess({ mode: 'RESTRICTED', principals: [{ type: 'USER', id: 'u-1', name: 'Ann', email: 'a@x.test' }] }));
    el.querySelector<HTMLInputElement>('input[value="TENANT"]')?.click();
    await settle(fixture);
    buttonByText(el, 'Save')?.click();
    await settle(fixture);
    const req = http.expectOne((r) => r.method === 'PUT');
    expect(req.request.body).toEqual({ mode: 'TENANT', principals: [] });
    req.flush(makeAccess({ version: 5 }));
  });

  it('removes a listed person and can discard the change', async () => {
    const { fixture, el } = await setup(makeAccess({ mode: 'RESTRICTED', principals: [{ type: 'USER', id: 'u-1', name: 'Ann Accountant', email: 'a@x.test' }] }));
    el.querySelector<HTMLButtonElement>('button[aria-label="Remove Ann Accountant"]')?.click();
    await settle(fixture);
    expect(el.textContent).toContain('Nobody is listed');
    buttonByText(el, 'Discard changes')?.click();
    await settle(fixture);
    expect(el.textContent).toContain('Ann Accountant');
  });

  it('asks the person to reload when the document changed meanwhile', async () => {
    const { fixture, http, el } = await setup(makeAccess({ mode: 'RESTRICTED', principals: [{ type: 'USER', id: 'u-1', name: 'Ann', email: 'a@x.test' }] }));
    el.querySelector<HTMLInputElement>('input[value="TENANT"]')?.click();
    await settle(fixture);
    buttonByText(el, 'Save')?.click();
    await settle(fixture);
    http.expectOne((r) => r.method === 'PUT').flush(apiError('DOCUMENT_VERSION_CONFLICT', 'x'), { status: 409, statusText: 'Conflict' });
    await settle(fixture);
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('changed by someone else');
    buttonByText(el, 'Reload')?.click();
    await settle(fixture);
    http.expectOne(ACCESS).flush(makeAccess({ version: 6 }));
    await settle(fixture);
    http.expectOne(DEPTS).flush(makePage([]));
  });

  it('cannot be edited while the document is archived', async () => {
    const { el } = await setup(makeAccess(), { editable: false });
    expect(buttonByText(el, 'Save')).toBeUndefined();
    expect(el.querySelector<HTMLFieldSetElement>('fieldset')?.disabled).toBe(true);
    expect(el.textContent).toContain('Restore the document');
  });

  it('shows a readable message when the access list cannot be loaded', async () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    const fixture = TestBed.createComponent(AccessPanel);
    fixture.componentRef.setInput('documentId', 'doc-1');
    const http = TestBed.inject(HttpTestingController);
    await settle(fixture);
    http.expectOne(ACCESS).flush(apiError('INTERNAL', 'boom', [], 'trace-3'), { status: 500, statusText: 'Server Error' });
    await settle(fixture);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('Something went wrong');
    expect(el.textContent).not.toContain('boom');
  });
});
