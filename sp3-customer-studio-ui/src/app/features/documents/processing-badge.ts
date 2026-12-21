import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { ProcessingStatus } from './document.models';
import { PROCESSING_LABEL } from './document.text';

/** Processing state as text; colour is only reinforcement. */
@Component({
  selector: 'app-processing-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="badge" [attr.data-status]="status()">{{ label() }}</span>`,
})
export class ProcessingBadge {
  readonly status = input.required<ProcessingStatus>();
  protected readonly label = computed(() => PROCESSING_LABEL[this.status()]);
}
