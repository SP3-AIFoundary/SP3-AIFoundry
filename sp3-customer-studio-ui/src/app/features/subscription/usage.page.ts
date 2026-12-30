import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { SubscriptionApi } from './subscription.api';
import { MyUsage, UsageBreakdown, UsageSummary, UsageTotals } from './subscription.models';
import { BREAKDOWN_LABEL, KIND_LABEL, costText, formatNumber } from './subscription.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * Usage (FR-USG-003). Everyone sees their own numbers; owners and administrators (TENANT_USAGE_READ) also see the
 * organisation's totals and a split by day, person, assistant, model or kind. Only counts, tokens and estimated cost: never
 * questions, answers or document text.
 */
@Component({
  selector: 'app-usage-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [StateMessage],
  templateUrl: './usage.page.html',
})
export class UsagePage {
  private readonly api = inject(SubscriptionApi);
  private readonly session = inject(SessionService);

  protected readonly breakdownLabel = BREAKDOWN_LABEL;
  protected readonly dimensions = Object.keys(BREAKDOWN_LABEL);
  protected readonly number = formatNumber;
  protected readonly cost = costText;

  protected readonly canSeeAll = computed(() => this.session.has('TENANT_USAGE_READ'));
  protected readonly by = signal('day');
  protected readonly from = signal('');
  protected readonly to = signal('');
  protected readonly phase = signal<Phase>('loading');
  protected readonly mine = signal<MyUsage | null>(null);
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
    this.api.myUsage(q).subscribe({
      next: (m) => {
        this.mine.set(m);
        if (!this.canSeeAll()) {
          this.phase.set('ready');
          return;
        }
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
    if (this.by() === 'day') return key;
    return label?.trim() ? label : key;
  }

  protected tokensNote(t: UsageTotals): string | null {
    return t.unreportedRequests > 0 ? `${formatNumber(t.unreportedRequests)} request(s) came back without token counts, so the tokens are a minimum.` : null;
  }
}
