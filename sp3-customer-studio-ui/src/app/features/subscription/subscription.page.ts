import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { QuotaStatusService } from './quota-status.service';
import { SubscriptionApi } from './subscription.api';
import { SubscriptionView } from './subscription.models';
import { LEVEL_LABEL, STATUS_LABEL, meterLimitText, meterValue } from './subscription.text';

type Phase = 'loading' | 'ready' | 'error';

/** The organisation's plan with every limit and how much of it is used this month (FR-SUB-003). Read only. */
@Component({
  selector: 'app-subscription-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, StateMessage],
  templateUrl: './subscription.page.html',
})
export class SubscriptionPage {
  private readonly api = inject(SubscriptionApi);
  private readonly quota = inject(QuotaStatusService);

  protected readonly statusLabel = STATUS_LABEL;
  protected readonly levelLabel = LEVEL_LABEL;
  protected readonly meterValue = meterValue;
  protected readonly meterLimitText = meterLimitText;

  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<SubscriptionView | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  constructor() {
    this.load();
  }

  protected load(): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.subscription().subscribe({
      next: (v) => {
        this.data.set(v);
        this.quota.view.set(v);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }
}
