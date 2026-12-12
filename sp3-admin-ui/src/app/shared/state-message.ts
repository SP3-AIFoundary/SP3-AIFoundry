import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/** Shared block for error, permission-denied and empty states. Action buttons are projected as content. */
@Component({
  selector: 'app-state-message',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="state" [attr.data-kind]="kind()" [attr.role]="role()">
      <h2>{{ heading() }}</h2>
      <p>{{ message() }}</p>
      @if (traceId()) {
        <p class="muted">Reference: <code>{{ traceId() }}</code></p>
      }
      <div class="actions"><ng-content /></div>
    </section>
  `,
})
export class StateMessage {
  readonly kind = input<'error' | 'denied' | 'empty'>('error');
  readonly heading = input.required<string>();
  readonly message = input<string>('');
  readonly traceId = input<string | null>(null);
  protected readonly role = computed(() => (this.kind() === 'empty' ? 'status' : 'alert'));
}
