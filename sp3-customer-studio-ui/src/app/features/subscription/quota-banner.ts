import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { QuotaStatusService } from './quota-status.service';
import { meterLimitText, meterValue } from './subscription.text';

/**
 * Shown under the header when a limit of the plan is at 80 % or more, or the subscription is suspended. The state is always in
 * words (never colour alone) and the banner links to the subscription page.
 */
@Component({
  selector: 'app-quota-banner',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink],
  template: `
    @if (quota.visible()) {
      <div class="quota-banner" [attr.data-level]="quota.suspended() ? 'REACHED' : quota.pressing()[0].level" role="status">
        @if (quota.suspended()) {
          <p><strong>Your subscription is suspended.</strong> Uploads and questions are paused. Contact your administrator.</p>
        }
        @if (quota.pressing().length > 0) {
          <p>
            <strong>{{ quota.pressing()[0].level === 'REACHED' ? 'A limit of your plan is reached.' : 'A limit of your plan is nearly used up.' }}</strong>
            @for (m of quota.pressing(); track m.key; let last = $last) {
              {{ m.label }}: {{ meterValue(m, m.used ?? 0) }} of {{ meterLimitText(m) }} ({{ m.level === 'REACHED' ? 'limit reached' : m.percent + '%' }}){{ last ? '.' : ';' }}
            }
            <a routerLink="/subscription">See your plan</a>
          </p>
        }
      </div>
    }
  `,
})
export class QuotaBanner {
  protected readonly quota = inject(QuotaStatusService);
  protected readonly meterValue = meterValue;
  protected readonly meterLimitText = meterLimitText;
}
