import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { NoticeService } from '../../shared/notice.service';
import { apiError, makeTenant, setValue } from '../../../testing/helpers';
import { TenantCreatePage } from './tenant-create.page';

@Component({ template: '' })
class DetailStub {}

async function setup() {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([
        { path: 'tenants/new', component: TenantCreatePage },
        { path: 'tenants/:id', component: DetailStub },
      ]),
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl('/tenants/new', TenantCreatePage);
  const el = harness.routeNativeElement as HTMLElement;
  const q = <T extends HTMLElement>(sel: string) => el.querySelector<T>(sel) as T;
  return { harness, http, el, q };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

function fillValid(q: <T extends HTMLElement>(s: string) => T): void {
  setValue(q<HTMLInputElement>('#c-name'), '  Acme Corp  ');
  setValue(q<HTMLInputElement>('#c-slug'), 'acme-corp');
  setValue(q<HTMLInputElement>('#c-email'), 'owner@acme.test');
}

describe('TenantCreatePage', () => {
  it('blocks an empty submit, shows required errors and sends nothing', async () => {
    const { harness, http, el, q } = await setup();
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectNone('/api/v1/tenants');
    expect(el.querySelectorAll('.error-text').length).toBe(3);
    expect(el.textContent).toContain('This field is required.');
    expect(q<HTMLInputElement>('#c-name').getAttribute('aria-invalid')).toBe('true');
  });

  it('explains an invalid slug before submitting', async () => {
    const { harness, el, q } = await setup();
    setValue(q<HTMLInputElement>('#c-slug'), 'Bad Slug');
    await settle(harness);
    expect(el.textContent).toContain('Use lowercase letters, digits and single hyphens');
  });

  it('rejects a malformed e-mail address', async () => {
    const { harness, el, q } = await setup();
    setValue(q<HTMLInputElement>('#c-email'), 'not-an-email');
    await settle(harness);
    expect(el.textContent).toContain('Enter a valid e-mail address.');
  });

  it('creates a tenant with trimmed values, omits an empty description and opens the detail page', async () => {
    const { harness, http, q } = await setup();
    fillValid(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);

    const req = http.expectOne('/api/v1/tenants');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ name: 'Acme Corp', slug: 'acme-corp', ownerContactEmail: 'owner@acme.test' });
    expect(q<HTMLButtonElement>('button[type="submit"]').disabled).toBe(true);

    req.flush(makeTenant({ tenantId: 'new-id' }), { status: 201, statusText: 'Created' });
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/tenants/new-id');
    expect(TestBed.inject(NoticeService).current()?.kind).toBe('success');
  });

  it('shows a duplicate-slug error on the slug field and lets the user retry', async () => {
    const { harness, http, el, q } = await setup();
    fillValid(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/tenants').flush(apiError('TENANT_SLUG_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);

    expect(el.querySelector('#c-slug-err')?.textContent).toContain('already in use');
    expect(q<HTMLInputElement>('#c-slug').getAttribute('aria-invalid')).toBe('true');
    expect(q<HTMLButtonElement>('button[type="submit"]').disabled).toBe(false);
    expect(TestBed.inject(Router).url).toBe('/tenants/new');

    setValue(q<HTMLInputElement>('#c-slug'), 'acme-corp-2');
    await settle(harness);
    expect(el.querySelector('#c-slug-err')).toBeNull();
  });

  it('maps server validation details (e.g. reserved slug) onto the right field', async () => {
    const { harness, http, el, q } = await setup();
    fillValid(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http
      .expectOne('/api/v1/tenants')
      .flush(
        apiError('VALIDATION_FAILED', 'The request is invalid.', [{ field: 'slug', message: 'This slug is reserved and cannot be used.' }]),
        { status: 400, statusText: 'Bad Request' },
      );
    await settle(harness);
    expect(el.querySelector('#c-slug-err')?.textContent).toContain('reserved');
    expect(el.querySelector('.banner')).toBeNull();
  });

  it('shows a permission banner for 403 and keeps the form data', async () => {
    const { harness, http, el, q } = await setup();
    fillValid(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/tenants').flush(apiError('FORBIDDEN'), { status: 403, statusText: 'Forbidden' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('You do not have permission');
    expect(q<HTMLInputElement>('#c-slug').value).toBe('acme-corp');
  });

  it('shows a generic banner with a reference for server errors', async () => {
    const { harness, http, el, q } = await setup();
    fillValid(q);
    q<HTMLFormElement>('form').dispatchEvent(new Event('submit'));
    await settle(harness);
    http.expectOne('/api/v1/tenants').flush(apiError('INTERNAL_ERROR'), { status: 500, statusText: 'Server Error' });
    await settle(harness);
    expect(el.querySelector('.banner')?.textContent).toContain('Something went wrong');
    expect(el.querySelector('.banner')?.textContent).toContain('trace-123');
  });
});
