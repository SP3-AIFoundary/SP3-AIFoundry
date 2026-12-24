import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

/** TEST-ONLY stand-in for AccessPanel, so page specs do not need to answer the panel's own requests. */
@Component({
  selector: 'app-access-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: '<section data-testid="access-panel-stub"></section>',
})
export class AccessPanelStub {
  readonly documentId = input.required<string>();
  readonly editable = input<boolean>(true);
  readonly changed = output<void>();
}
