import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/auth/session.service';
import { apiError, buttonByText, makePage, makeSessionUser, setValue } from '../../../testing/helpers';
import { NoticeService } from '../../shared/notice.service';
import { makeDepartment, makeDepartmentDetail } from './access.testing';
import { DepartmentsPage } from './departments.page';

const LIST = (r: { url: string }) => r.url === '/api/v1/departments';

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

async function setup(permissions = ['TENANT_USER_READ', 'TENANT_USER_MANAGE']) {
  TestBed.configureTestingModule({
    providers: [provideRouter([{ path: 'departments', component: DepartmentsPage }]), provideHttpClient(), provideHttpClientTesting()],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/departments', DepartmentsPage);
  harness.detectChanges();
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

describe('DepartmentsPage', () => {
  it('lists the departments with their member counts and links to each', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([makeDepartment(), makeDepartment({ departmentId: 'dep-2', name: 'Legal', memberCount: 3 })]));
    await settle(harness);
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
    expect(el.querySelector('a[href="/departments/dep-2"]')?.textContent).toContain('Legal');
    expect(el.textContent).toContain('3');
  });

  it('says so when there are no departments yet', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    expect(el.textContent).toContain('No departments yet');
  });

  it('shows a readable error with a way to try again', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(apiError('INTERNAL', 'boom', [], 'trace-9'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    expect(el.textContent).toContain('Something went wrong');
    expect(el.textContent).toContain('trace-9');
    expect(el.textContent).not.toContain('boom');
    buttonByText(el, 'Try again')?.click();
    await settle(harness);
    http.expectOne(LIST).flush(makePage([]));
  });

  it('offers the create form only to people who may manage users', async () => {
    const { harness, http, el } = await setup(['TENANT_USER_READ']);
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    expect(el.querySelector('#d-name')).toBeNull();
  });

  it('asks for a name before sending anything', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    buttonByText(el, 'Create department')?.click();
    await settle(harness);
    http.expectNone('/api/v1/departments');
    expect(el.querySelector('#d-name-err')?.textContent).toContain('required');
  });

  it('creates a department, tells the person and opens it', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    const router = TestBed.inject(Router);
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    setValue(el.querySelector<HTMLInputElement>('#d-name')!, '  Finance ');
    setValue(el.querySelector<HTMLInputElement>('#d-desc')!, '');
    buttonByText(el, 'Create department')?.click();
    await settle(harness);
    const req = http.expectOne((r) => r.method === 'POST' && r.url === '/api/v1/departments');
    expect(req.request.body).toEqual({ name: 'Finance', description: null });
    req.flush(makeDepartmentDetail(), { status: 201, statusText: 'Created' });
    await settle(harness);
    expect(navigate).toHaveBeenCalledWith(['/departments', 'dep-1']);
    expect(TestBed.inject(NoticeService).current()?.text).toContain('Department created');
  });

  it('shows the name conflict next to the form and keeps what was typed', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    setValue(el.querySelector<HTMLInputElement>('#d-name')!, 'Finance');
    buttonByText(el, 'Create department')?.click();
    await settle(harness);
    http.expectOne((r) => r.method === 'POST').flush(apiError('DEPARTMENT_NAME_CONFLICT', 'dup'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('A department with this name already exists');
    expect(el.querySelector<HTMLInputElement>('#d-name')?.value).toBe('Finance');
  });

  it('shows the server message of a rejected name next to the field', async () => {
    const { harness, http, el } = await setup();
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    setValue(el.querySelector<HTMLInputElement>('#d-name')!, 'x');
    buttonByText(el, 'Create department')?.click();
    await settle(harness);
    http.expectOne((r) => r.method === 'POST').flush(apiError('VALIDATION_FAILED', 'bad', [{ field: 'name', message: 'Name has bad characters.' }]), { status: 400, statusText: 'Bad Request' });
    await settle(harness);
    expect(el.querySelector('#d-name-err')?.textContent).toContain('Name has bad characters.');
  });
});
