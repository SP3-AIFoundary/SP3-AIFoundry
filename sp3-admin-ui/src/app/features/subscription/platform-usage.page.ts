import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { SubscriptionAdminApi } from './subscription.api';
import { UsageBreakdown, UsageSummary, UsageTotals } from './subscription.models';
import { formatNumber } from './subscription.rules';
import { BREAKDOWN_LABEL, KIND_LABEL } from './subscription.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * Platform usage (FR-USG-002): requests, tokens and estimated cost across tenants, by tenant, model, day or kind of request.
 * The platform never sees users, assistants, questions or answers here: only counts per tenant.
 */
@Component({
  selector: 'app-platform-usage-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [StateMessage],
  templateUrl: './platform-usage.page.html',
})
export class PlatformUsagePage {
  private readonly api = inject(SubscriptionAdminApi);

  protected readonly breakdownLabel = BREAKDOWN_LABEL;
  protected readonly dimensions = Object.keys(BREAKDOWN_LABEL);
  protected readonly number = formatNumber;

  protected readonly by = signal('tenant');
  protected readonly from = signal('');
  protected readonly to = signal('');
  protected readonly phase = signal<Phase>('loading');
  protected readonly summary = signal<UsageSummary | null>(null);
  protected readonly breakdown = signal<UsageBreakdown | null>(null);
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
    const q = { from: this.from() || undefined, to: this.to() || undefined, by: this.by() };
    this.api.usageSummary(q).subscribe({
      next: (s) => {
        this.api.usageBreakdown(q).subscribe({
          next: (b) => {
            this.summary.set(s);
            this.breakdown.set(b);
            this.phase.set('ready');
          },
          error: (e: unknown) => this.fail(e),
        });
      },
      error: (e: unknown) => this.fail(e),
    });
  }

  private fail(e: unknown): void {
    this.problem.set(toApiProblem(e));
    this.phase.set('error');
  }

  protected setBy(value: string): void {
    this.by.set(value);
    this.load();
  }

  protected rowName(key: string, label: string | null): string {
    if (this.by() === 'kind') return KIND_LABEL[key] ?? key;
    return label?.trim() ? label : key === '' ? 'No model (refused)' : key;
  }

  protected cost(t: UsageTotals): string {
    if (t.estimatedCost.length === 0) return t.requests > 0 && t.unknownCostRequests > 0 ? 'Unknown' : '-';
    return t.estimatedCost.map((m) => `${m.amount} ${m.currency}`).join(', ');
  }

  protected tokensNote(t: UsageTotals): string | null {
    return t.unreportedRequests > 0 ? `${formatNumber(t.unreportedRequests)} request(s) came back without token counts, so the tokens are a minimum.` : null;
  }
}
