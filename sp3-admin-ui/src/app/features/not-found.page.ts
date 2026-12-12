import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { StateMessage } from '../shared/state-message';

@Component({
  selector: 'app-not-found-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, StateMessage],
  template: `
    <app-state-message kind="error" heading="Page not found" message="This page does not exist.">
      <a class="btn" routerLink="/tenants">Go to tenants</a>
    </app-state-message>
  `,
})
export class NotFoundPage {}
