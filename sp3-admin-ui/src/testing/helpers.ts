import { Tenant } from '../app/features/tenants/tenant.models';

export function makeTenant(overrides: Partial<Tenant> = {}): Tenant {
  return {
    tenantId: 'abc',
    name: 'Acme Corp',
    slug: 'acme-corp',
    status: 'PENDING',
    description: null,
    ownerContactEmail: 'owner@acme.test',
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    createdBy: '00000000-0000-0000-0000-00000000ad01',
    updatedBy: '00000000-0000-0000-0000-00000000ad01',
    version: 0,
    allowedTransitions: ['ACTIVE', 'CLOSED'],
    ...overrides,
  };
}

export function makePage<T>(items: T[], extra: Partial<{ page: number; size: number; totalElements: number; totalPages: number }> = {}) {
  return {
    items,
    page: 0,
    size: 20,
    totalElements: items.length,
    totalPages: items.length === 0 ? 0 : 1,
    ...extra,
  };
}

/** API error body in the Platform Core contract. */
export function apiError(code: string, message = 'msg', details: { field: string; message: string }[] = [], traceId = 'trace-123') {
  return { code, message, traceId, details };
}

/** Sets a form control value the way a user would (input + blur events). */
export function setValue(el: HTMLInputElement | HTMLTextAreaElement, value: string): void {
  el.value = value;
  el.dispatchEvent(new Event('input', { bubbles: true }));
  el.dispatchEvent(new Event('blur', { bubbles: true }));
}

export function buttonByText(root: HTMLElement, text: string): HTMLButtonElement | undefined {
  return Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.trim() === text);
}

/** jsdom does not implement <dialog>.showModal()/close(); this gives tests the same observable behaviour. */
export function installDialogPolyfill(): void {
  const proto = HTMLDialogElement.prototype as unknown as Record<string, unknown>;
  proto['showModal'] = function (this: HTMLDialogElement) {
    this.setAttribute('open', '');
  };
  proto['close'] = function (this: HTMLDialogElement) {
    if (this.hasAttribute('open')) {
      this.removeAttribute('open');
      this.dispatchEvent(new Event('close'));
    }
  };
}
