import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { Tenant } from '../tenants/tenant.models';
import { LimitsEditor } from './limits-editor';
import { Plan, SubscriptionStatus, TenantSubscription } from './subscription.models';
import { SubscriptionAdminApi } from './subscription.api';
import { LIMIT_DEFS, LimitInputs, describeLimit, emptyInputs, limitsToInputs, overageText, overriddenKeys, parseLimitInputs } from './subscription.rules';
import { SUBSCRIPTION_STATUS_HELP, SUBSCRIPTION_STATUS_LABEL, subscriptionCodeHint } from './subscription.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * "Plan and limits" section of the tenant page (FR-SUB-002). Shown only to operators who hold PLATFORM_PLAN_MANAGE.
 * A tenant with no subscription yet is shown on the DEFAULT plan; saving here creates its subscription.
 */
@Component({
  selector: 'app-tenant-subscription-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, LimitsEditor, StateMessage],
  templateUrl: './tenant-subscription.panel.html',
})
export class TenantSubscriptionPanel {
  private readonly api = inject(SubscriptionAdminApi);
  private readonly session = inject(SessionService);

  readonly tenant = input.required<Tenant>();

  protected readonly defs = LIMIT_DEFS;
  protected readonly describeLimit = describeLimit;
  protected readonly overageText = overageText;
  protected readonly overriddenKeys = overriddenKeys;
  protected readonly statusLabel = SUBSCRIPTION_STATUS_LABEL;
  protected readonly statusHelp = SUBSCRIPTION_STATUS_HELP;
  protected readonly statuses: SubscriptionStatus[] = ['TRIAL', 'ACTIVE', 'SUSPENDED'];

  protected readonly canRead = computed(() => this.session.has('PLATFORM_PLAN_MANAGE'));
  protected readonly canChange = computed(() => this.canRead() && this.tenant().status !== 'CLOSED');
  protected readonly phase = signal<Phase>('loading');
  protected readonly sub = signal<TenantSubscription | null>(null);
  protected readonly plans = signal<Plan[]>([]);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly editing = signal(false);
  protected readonly formPlan = signal('');
  protected readonly formStatus = signal<SubscriptionStatus>('ACTIVE');
  protected readonly formOverrides = signal<LimitInputs>(emptyInputs());
  protected readonly submitted = signal(false);
  protected readonly busy = signal(false);
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);
  protected readonly success = signal<string | null>(null);

  protected readonly parsed = computed(() => parseLimitInputs(this.formOverrides()));
  protected readonly overrideErrors = computed(() => (this.submitted() ? this.parsed().errors : {}));
  /** Only active plans can be chosen; the tenant's current plan stays listed even if it was retired since. */
  protected readonly choices = computed(() => {
    const current = this.sub()?.planId;
    return this.plans().filter((p) => p.status === 'ACTIVE' || p.id === current);
  });

  constructor() {
    effect(() => {
      const id = this.tenant().tenantId;
      untracked(() => {
        if (this.canRead()) this.load(id);
      });
    });
  }

  protected load(tenantId: string = this.tenant().tenantId): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.tenantSubscription(tenantId).subscribe({
      next: (s) => {
        this.sub.set(s);
        this.phase.set('ready');
        this.api.plans().subscribe({ next: (p) => this.plans.set(p), error: () => this.plans.set([]) });
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected edit(): void {
    const s = this.sub();
    if (!s) return;
    this.formPlan.set(s.planId);
    this.formStatus.set(s.status);
    this.formOverrides.set(limitsToInputs(s.limitOverrides));
    this.submitted.set(false);
    this.banner.set(null);
    this.success.set(null);
    this.editing.set(true);
  }

  protected cancel(): void {
    this.editing.set(false);
    this.banner.set(null);
  }

  protected save(): void {
    const s = this.sub();
    this.submitted.set(true);
    if (!s || !this.formPlan() || Object.keys(this.parsed().errors).length > 0) return;
    this.busy.set(true);
    this.banner.set(null);
    this.api
      .assign(this.tenant().tenantId, s.fallback ? null : s.version, {
        planId: this.formPlan(),
        status: this.formStatus(),
        limitOverrides: this.parsed().limits,
      })
      .subscribe({
        next: (updated) => {
          this.busy.set(false);
          this.sub.set(updated);
          this.editing.set(false);
          this.success.set('The plan and limits of this tenant were saved.');
        },
        error: (e: unknown) => {
          this.busy.set(false);
          const problem = toApiProblem(e);
          const v = describeProblem(problem);
          this.banner.set({ heading: v.heading, message: subscriptionCodeHint(problem.code) ?? v.message, traceId: problem.traceId });
        },
      });
  }

  protected setPlan(id: string): void {
    this.formPlan.set(id);
  }

  protected setStatus(value: string): void {
    this.formStatus.set(value === 'TRIAL' || value === 'SUSPENDED' ? value : 'ACTIVE');
  }
}
