import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { STATUS_LABEL } from '../features/tenants/tenant.status';
import { TenantStatus } from '../features/tenants/tenant.models';

/** Status is always conveyed as text; colour is only reinforcement. API and UI show the same value. */
@Component({
  selector: 'app-status-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="badge" [attr.data-status]="status()">{{ label() }}</span>`,
})
export class StatusBadge {
  readonly status = input.required<TenantStatus>();
  protected readonly label = computed(() => STATUS_LABEL[this.status()]);
}
