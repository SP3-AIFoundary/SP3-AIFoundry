import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { StateMessage } from '../../shared/state-message';

@Component({
  selector: 'app-forbidden-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, StateMessage],
  template: `
    <app-state-message
      kind="denied"
      heading="You do not have permission"
      message="Your account is not allowed to open this page. Ask a platform administrator to grant access."
    >
      <a class="btn" routerLink="/">Back to start</a>
    </app-state-message>
  `,
})
export class ForbiddenPage {}
