import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { AssistantStatus } from './assistant.models';
import { STATUS_LABEL } from './assistant.text';

/** Status is always conveyed as text; colour is only reinforcement. "Needs attention" is a second badge, not a colour. */
@Component({
  selector: 'app-assistant-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="badge" [attr.data-status]="status()">{{ label() }}</span>
    @if (needsAttention()) {
      <span class="badge" data-status="ATTENTION">Needs attention</span>
    }`,
})
export class AssistantBadge {
  readonly status = input.required<AssistantStatus>();
  readonly needsAttention = input<boolean>(false);
  protected readonly label = computed(() => STATUS_LABEL[this.status()]);
}
