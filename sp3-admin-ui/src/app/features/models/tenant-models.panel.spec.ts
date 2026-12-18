import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, buttonByText, makePage, makeSessionUser, makeTenant } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { Tenant } from '../tenants/tenant.models';
import { makeAccess, makeModel } from './model.testing';
import { TenantModelsPanel } from './tenant-models.panel';

const ACCESS = '/api/v1/tenants/abc/model-access';
const MODELS = (r: { url: string }) => r.url === '/api/v1/platform/models';

function setup(permissions = ['PLATFORM_TENANT_MODEL_MANAGE', 'PLATFORM_MODEL_READ'], tenant: Tenant = makeTenant({ status: 'ACTIVE' })) {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(TenantModelsPanel);
  fixture.componentRef.setInput('tenant', tenant);
  fixture.detectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };
  return { http, el, settle };
}

describe('TenantModelsPanel', () => {
  it('shows nothing and calls nothing without the permission', async () => {
    const { http, el, settle } = setup(['PLATFORM_TENANT_READ']);
    await settle();
    http.expectNone(ACCESS);
    expect(el.textContent?.trim()).toBe('');
  });

  it('says plainly that a tenant with no enabled model has no AI access', async () => {
    const { http, el, settle } = setup();
    http.expectOne(ACCESS).flush([]);
    http.expectOne(MODELS).flush(makePage([]));
    await settle();
    expect(el.textContent).toContain('No model has been enabled');
  });

  it('shows an error with the trace reference and can retry', async () => {
    const { http, el, settle } = setup();
    http.expectOne(ACCESS).flush(apiError('SERVER_ERROR', 'x', [], 'trace-3'), { status: 500, statusText: 'Server Error' });
    await settle();
    expect(el.textContent).toContain('trace-3');
    buttonByText(el, 'Try again')?.click();
    http.expectOne(ACCESS).flush([]);
    http.expectOne(MODELS).flush(makePage([]));
    await settle();
    expect(el.textContent).toContain('No model has been enabled');
  });

  it('disables an enabled model', async () => {
    const { http, el, settle } = setup();
    http.expectOne(ACCESS).flush([makeAccess()]);
    http.expectOne(MODELS).flush(makePage([makeModel({ status: 'ACTIVE' })]));
    await settle();
    expect(el.querySelector('tbody')?.textContent).toContain('Enabled');
    buttonByText(el, 'Disable')?.click();
    const req = http.expectOne(ACCESS);
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ modelId: 'm1', purpose: 'CHAT', enabled: false });
    req.flush(makeAccess({ enabled: false, version: 1 }));
    await settle();
    expect(el.textContent).toContain('is now disabled for this tenant');
    expect(buttonByText(el, 'Enable')).toBeDefined();
  });

  it('offers only models not yet enabled, per supported purpose, and enables the selection', async () => {
    const { http, el, settle } = setup();
    http.expectOne(ACCESS).flush([makeAccess()]);
    http
      .expectOne(MODELS)
      .flush(makePage([makeModel({ status: 'ACTIVE' }), makeModel({ modelId: 'm2', displayName: 'Embed Two', supportsChat: false, supportsEmbedding: true, embeddingDimensions: 768 })]));
    await settle();
    const options = Array.from(el.querySelectorAll('#tm-add option')).map((o) => o.textContent ?? '');
    expect(options.length).toBe(1);
    expect(options[0]).toContain('Embed Two');
    el.querySelector('form[aria-label="Enable a model for this tenant"]')?.dispatchEvent(new Event('submit'));
    const req = http.expectOne(ACCESS);
    expect(req.request.body).toEqual({ modelId: 'm2', purpose: 'EMBEDDING', enabled: true });
    req.flush(makeAccess({ configId: 'c2', modelId: 'm2', displayName: 'Embed Two', purpose: 'EMBEDDING' }));
    await settle();
    expect(el.querySelectorAll('tbody tr').length).toBe(2);
  });

  it('explains a refusal, for example an inactive provider', async () => {
    const { http, el, settle } = setup();
    http.expectOne(ACCESS).flush([makeAccess({ enabled: false })]);
    http.expectOne(MODELS).flush(makePage([]));
    await settle();
    buttonByText(el, 'Enable')?.click();
    http.expectOne(ACCESS).flush(apiError('PROVIDER_NOT_ACTIVE', 'x'), { status: 409, statusText: 'Conflict' });
    await settle();
    expect(el.textContent).toContain('provider of this model is not active');
  });

  it('is read only for a closed tenant', async () => {
    const { http, el, settle } = setup(undefined, makeTenant({ status: 'CLOSED' }));
    http.expectOne(ACCESS).flush([makeAccess()]);
    http.expectOne(MODELS).flush(makePage([]));
    await settle();
    expect(buttonByText(el, 'Disable')).toBeUndefined();
    expect(el.querySelector('#tm-add')).toBeNull();
  });
});
