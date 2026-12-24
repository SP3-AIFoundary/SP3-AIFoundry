import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, installDialogPolyfill, makePage, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { DepartmentDetail } from './access.models';
import { makeDepartment, makeDepartmentDetail, makeMember, makeTenantMember } from './access.testing';
import { DepartmentDetailPage } from './department-detail.page';

const URL_ = '/api/v1/departments/dep-1';

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

async function setup(detail: DepartmentDetail = makeDepartmentDetail(), permissions = ['TENANT_USER_READ', 'TENANT_USER_MANAGE']) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'departments/:id', component: DepartmentDetailPage }], withComponentInputBinding()), provideHttpClient(), provideHttpClientTesting()],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/departments/dep-1', DepartmentDetailPage);
  harness.detectChanges();
  http.expectOne(URL_).flush(detail);
  await settle(harness);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

describe('DepartmentDetailPage', () => {
  it('shows the department and its members', async () => {
    const { el } = await setup(makeDepartmentDetail({ members: [makeMember(), makeMember({ userId: 'u-2', displayName: 'Cy Clerk', email: 'cy@acme.test' })] }));
    expect(el.querySelector('h1')?.textContent).toContain('Finance');
    expect(el.querySelectorAll('#members-h ~ .table-wrap tbody tr').length).toBe(2);
    expect(el.textContent).toContain('cy@acme.test');
  });

  it('is read-only for people who may only read users', async () => {
    const { el } = await setup(makeDepartmentDetail(), ['TENANT_USER_READ']);
    expect(el.querySelector('#dd-name')).toBeNull();
    expect(buttonByText(el, 'Delete department')).toBeUndefined();
    expect(buttonByText(el, 'Save members')).toBeUndefined();
    expect(el.querySelector('button[aria-label^="Remove"]')).toBeNull();
  });

  it('shows a clear message when the department does not exist', async () => {
    installDialogPolyfill();
    TestBed.configureTestingModule({
      providers: [provideRouter([{ path: 'departments/:id', component: DepartmentDetailPage }], withComponentInputBinding()), provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).user.set(makeSessionUser({ permissions: ['TENANT_USER_READ'] }));
    const harness = await RouterTestingHarness.create();
    const http = TestBed.inject(HttpTestingController);
    await harness.navigateByUrl('/departments/dep-1', DepartmentDetailPage);
    harness.detectChanges();
    http.expectOne(URL_).flush(apiError('DEPARTMENT_NOT_FOUND', 'x'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    const el = harness.routeNativeElement as HTMLElement;
    expect(el.textContent).toContain('Department not found');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('saves a new name with the department version as If-Match', async () => {
    const { harness, http, el } = await setup();
    expect(buttonByText(el, 'Save details')?.disabled).toBe(true);
    setValue(el.querySelector<HTMLInputElement>('#dd-name')!, ' Finance and Tax ');
    await settle(harness);
    buttonByText(el, 'Save details')?.click();
    await settle(harness);
    const req = http.expectOne((r) => r.method === 'PUT' && r.url === URL_);
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    expect(req.request.body).toEqual({ name: 'Finance and Tax', description: 'Money people' });
    req.flush(makeDepartmentDetail({ department: makeDepartment({ name: 'Finance and Tax', version: 3 }) }));
    await settle(harness);
    expect(el.querySelector('h1')?.textContent).toContain('Finance and Tax');
    expect(TestBed.inject(NoticeService).current()?.text).toBe('Department saved.');
  });

  it('removes a member only on save, and sends the complete list', async () => {
    const { harness, http, el } = await setup(makeDepartmentDetail({ members: [makeMember(), makeMember({ userId: 'u-2', displayName: 'Cy Clerk', email: 'cy@acme.test' })] }));
    el.querySelector<HTMLButtonElement>('button[aria-label="Remove Ann Accountant"]')?.click();
    await settle(harness);
    http.expectNone((r) => r.method === 'PUT');
    expect(el.textContent).toContain('unsaved changes');
    buttonByText(el, 'Save members')?.click();
    await settle(harness);
    const req = http.expectOne((r) => r.method === 'PUT' && r.url === `${URL_}/members`);
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    expect(req.request.body).toEqual({ userIds: ['u-2'] });
    req.flush(makeDepartmentDetail({ members: [makeMember({ userId: 'u-2', displayName: 'Cy Clerk', email: 'cy@acme.test' })] }));
    await settle(harness);
    expect(el.querySelectorAll('#members-h ~ .table-wrap tbody tr').length).toBe(1);
    expect(el.textContent).not.toContain('unsaved changes');
  });

  it('discards unsaved member changes', async () => {
    const { harness, el } = await setup();
    el.querySelector<HTMLButtonElement>('button[aria-label="Remove Ann Accountant"]')?.click();
    await settle(harness);
    expect(el.textContent).toContain('This department has no members');
    buttonByText(el, 'Discard changes')?.click();
    await settle(harness);
    expect(el.textContent).toContain('Ann Accountant');
  });

  it('finds a person and adds them to the list without offering people already in it', async () => {
    const { harness, http, el } = await setup();
    setValue(el.querySelector<HTMLInputElement>('#dd-add')!, 'bo');
    await new Promise((r) => setTimeout(r, 400));
    const req = http.expectOne((r) => r.url === '/api/v1/users');
    req.flush(makePage([makeTenantMember(), makeTenantMember({ userId: 'u-1', displayName: 'Ann Accountant', email: 'ann@acme.test' })]));
    await settle(harness);
    expect(el.querySelector('button[aria-label="Add Ann Accountant"]')).toBeNull();
    el.querySelector<HTMLButtonElement>('button[aria-label="Add Bob Builder"]')?.click();
    await settle(harness);
    expect(el.querySelectorAll('#members-h ~ .table-wrap tbody tr').length).toBe(2);
    expect(el.querySelector('button[aria-label="Add Bob Builder"]')).toBeNull();
  });

  it('tells the person to reload when someone else changed the department', async () => {
    const { harness, http, el } = await setup();
    el.querySelector<HTMLButtonElement>('button[aria-label="Remove Ann Accountant"]')?.click();
    await settle(harness);
    buttonByText(el, 'Save members')?.click();
    await settle(harness);
    http.expectOne((r) => r.method === 'PUT').flush(apiError('DEPARTMENT_VERSION_CONFLICT', 'stale'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('changed by someone else');
    buttonByText(el, 'Reload department')?.click();
    await settle(harness);
    http.expectOne(URL_).flush(makeDepartmentDetail());
  });

  it('deletes after confirmation and returns to the list', async () => {
    const { harness, http, el } = await setup();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    buttonByText(el, 'Delete department')?.click();
    await settle(harness);
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    el.querySelector<HTMLButtonElement>('dialog button[type="submit"]')?.click();
    await settle(harness);
    const req = http.expectOne((r) => r.method === 'DELETE');
    expect(req.request.headers.get('If-Match')).toBe('"2"');
    req.flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(navigate).toHaveBeenCalledWith(['/departments']);
    expect(TestBed.inject(NoticeService).current()?.text).toBe('Department deleted.');
  });

  it('explains why a department that protects a document cannot be deleted', async () => {
    const { harness, http, el } = await setup();
    buttonByText(el, 'Delete department')?.click();
    await settle(harness);
    el.querySelector<HTMLButtonElement>('dialog button[type="submit"]')?.click();
    await settle(harness);
    http.expectOne((r) => r.method === 'DELETE').flush(apiError('DEPARTMENT_IN_USE', 'x'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('dialog [role="alert"]')?.textContent).toContain('Department still in use');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
  });
});
